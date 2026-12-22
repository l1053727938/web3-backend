package com.ray.web3.service.impl;

import com.ray.web3.config.DepositProperties;
import com.ray.web3.config.InfuraProperties;
import com.ray.web3.config.SweepProperties;
import com.ray.web3.consts.SweepConsts;
import com.ray.web3.mapper.DepositWalletMapper;
import com.ray.web3.mapper.SweepBatchMapper;
import com.ray.web3.mapper.SweepItemMapper;
import com.ray.web3.model.entity.DepositWallet;
import com.ray.web3.model.entity.SweepBatch;
import com.ray.web3.model.entity.SweepItem;
import com.ray.web3.model.vo.SweepBatchVO;
import com.ray.web3.model.vo.SweepRunResult;
import com.ray.web3.service.ChainService;
import com.ray.web3.service.GasEstimateService;
import com.ray.web3.service.SweepNonceService;
import com.ray.web3.service.SweepService;
import com.ray.web3.service.TokenBalanceService;
import com.ray.web3.service.TokenMetadataService;
import com.ray.web3.util.MoneyUtils;
import com.ray.web3.util.TransactionSendLimiter;
import com.ray.web3.util.TransactionSigner;
import com.ray.web3.wallet.HdAddressDeriver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Hash;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.methods.response.EthSendTransaction;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 归集实现（第 6 周 Day 5-6）
 * <p>
 * 流程：重试 INIT 明细 → 在途检查 → 扫描 USER 充值地址余额 → dust 三条件 →
 * 按币种建批次/明细 → 逐笔 ERC-20 {@code transfer} 到归集目标。
 * <p>
 * 安全边界：
 * <ul>
 *   <li>来源地址 nonce 走独立 {@code sweep_nonce}，与提币/补充隔离；</li>
 *   <li>只从 USER 充值地址归集，不碰热钱包/归集账户；</li>
 *   <li>来源地址必须先有 ETH 支付 gas，否则明细直接 FAILED；</li>
 *   <li>所有发送前过 {@link TransactionSendLimiter}。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SweepServiceImpl implements SweepService {

    private static final DateTimeFormatter NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final int ERROR_MESSAGE_MAX_LEN = 512;

    private final SweepProperties sweepProperties;
    private final DepositProperties depositProperties;
    private final DepositWalletMapper depositWalletMapper;
    private final HdAddressDeriver hdAddressDeriver;
    private final TokenBalanceService tokenBalanceService;
    private final TokenMetadataService tokenMetadataService;
    private final ObjectProvider<GasEstimateService> gasEstimateService;
    private final ChainService chainService;
    private final SweepNonceService sweepNonceService;
    private final SweepBatchMapper sweepBatchMapper;
    private final SweepItemMapper sweepItemMapper;
    private final Web3j web3j;
    private final InfuraProperties infuraProperties;
    private final TransactionSendLimiter transactionSendLimiter;

    @Override
    public SweepRunResult runOnce() {
        if (!sweepProperties.isEnabled()) {
            return result("DISABLED", List.of(), 0, "web3.sweep.enabled=false");
        }
        String toAddress = sweepProperties.getToAddress();
        if (toAddress == null || toAddress.isBlank()) {
            return result("CONFIG_ERROR", List.of(), 0,
                    "未配置 web3.sweep.to-address");
        }
        GasEstimateService gasEstimate = gasEstimateService.getIfAvailable();
        if (gasEstimate == null) {
            return result("CONFIG_ERROR", List.of(), 0,
                    "提币/Gas 估算未启用（web3.withdraw.enabled=false）");
        }
        String to = toAddress.trim().toLowerCase(Locale.ROOT);
        long chainId = infuraProperties.getChainId();

        // 1) 先重试网络不确定的 INIT 明细（原样重发）
        retryInitItems(chainId);
        if (sweepItemMapper.countInFlight() > 0) {
            return result("IN_FLIGHT", List.of(), 0, "存在 INIT/BROADCAST 归集明细");
        }

        // 2) 扫描 USER 充值地址 × 白名单 token
        List<String> contracts = effectiveContracts();
        if (contracts.isEmpty()) {
            return result("NO_CANDIDATES", List.of(), 0, "归集 token 白名单为空");
        }
        int maxAddresses = Math.max(1, sweepProperties.getMaxAddressesPerRun());
        List<DepositWallet> wallets = depositWalletMapper.selectUserWalletsForSweep(chainId, maxAddresses);
        if (wallets.isEmpty()) {
            return result("NO_CANDIDATES", List.of(), 0, "没有可扫描的 USER 充值地址");
        }

        Map<String, List<Candidate>> byContract = discover(wallets, contracts);
        if (byContract.isEmpty()) {
            return result("NO_CANDIDATES", List.of(), 0, "没有达到归集条件的地址");
        }

        // 3) 按币种创建批次并逐笔发送
        List<String> batchNos = new ArrayList<>();
        int itemCount = 0;
        for (Map.Entry<String, List<Candidate>> entry : byContract.entrySet()) {
            String contract = entry.getKey();
            List<Candidate> candidates = entry.getValue();
            String currency = tokenMetadataService.symbol(contract);
            String batchNo = nextBatchNo();
            BigInteger totalRaw = candidates.stream()
                    .map(c -> c.rawAmount).reduce(BigInteger.ZERO, BigInteger::add);
            BigDecimal totalDisplay = candidates.stream()
                    .map(c -> c.displayAmount).reduce(BigDecimal.ZERO, BigDecimal::add);

            SweepBatch batch = new SweepBatch();
            batch.setBatchNo(batchNo);
            batch.setChainId(chainId);
            batch.setCurrency(currency);
            batch.setContractAddress(contract);
            batch.setToAddress(to);
            batch.setTotalAmount(totalDisplay.toPlainString());
            batch.setTotalRawAmount(totalRaw.toString());
            batch.setItemCount(candidates.size());
            batch.setStatus(SweepConsts.BatchStatus.INIT);
            sweepBatchMapper.insert(batch);

            for (Candidate candidate : candidates) {
                execute(candidate, batchNo, chainId, to, gasEstimate);
                itemCount++;
            }
            refreshBatchStatus(batchNo);
            batchNos.add(batchNo);
            log.info("[sweep] 批次 {} 创建完成 currency={} items={} totalRaw={}",
                    batchNo, currency, candidates.size(), totalRaw);
        }

        return result("SENT", batchNos, itemCount, "created " + batchNos.size() + " batch(es)");
    }

    @Override
    public SweepBatchVO queryBatch(String batchNo) {
        SweepBatch batch = sweepBatchMapper.selectByBatchNo(batchNo);
        if (batch == null) {
            throw new IllegalArgumentException("归集批次不存在: " + batchNo);
        }
        return new SweepBatchVO(batch, sweepItemMapper.selectByBatchNo(batchNo));
    }

    // ------------------------------------------------------------------
    // 扫描
    // ------------------------------------------------------------------

    private Map<String, List<Candidate>> discover(List<DepositWallet> wallets, List<String> contracts) {
        Map<String, List<Candidate>> byContract = new LinkedHashMap<>();
        int maxCurrencies = Math.max(1, sweepProperties.getMaxCurrenciesPerAddress());
        for (DepositWallet wallet : wallets) {
            Integer derivationIndex = wallet.getDerivationIndex();
            if (derivationIndex == null) {
                continue;
            }
            Credentials credentials;
            try {
                credentials = hdAddressDeriver.credentialsByIndex(derivationIndex);
            } catch (Exception e) {
                log.warn("[sweep] 派生私钥失败，跳过 address={} index={}: {}",
                        wallet.getAddress(), derivationIndex, e.getMessage());
                continue;
            }
            String derivedAddress = TransactionSigner.addressOf(credentials);
            if (!derivedAddress.equalsIgnoreCase(wallet.getAddress())) {
                log.warn("[sweep] 派生地址与登记地址不一致，跳过 registered={} derived={}",
                        wallet.getAddress(), derivedAddress);
                continue;
            }

            List<Candidate> eligible = new ArrayList<>();
            for (String contract : contracts) {
                try {
                    BigInteger balance = tokenBalanceService.balanceOf(contract, derivedAddress);
                    int decimals = tokenMetadataService.decimals(contract);
                    BigInteger minRaw = MoneyUtils.toRaw(sweepProperties.getMinAmount(), decimals);
                    if (balance.compareTo(minRaw) >= 0) {
                        BigDecimal display = MoneyUtils.toDisplay(balance, decimals);
                        eligible.add(new Candidate(wallet.getAddress(), credentials, contract,
                                balance, display, decimals));
                    }
                } catch (Exception e) {
                    log.warn("[sweep] 查询余额失败，跳过 address={} contract={}: {}",
                            derivedAddress, contract, e.getMessage());
                }
            }
            if (eligible.isEmpty()) {
                continue;
            }
            // dust 第三条件：单地址待归集币种数必须 < 上限
            if (eligible.size() >= maxCurrencies) {
                log.info("[sweep] 地址待归集币种数 {} >= 上限 {}，本轮跳过 address={}",
                        eligible.size(), maxCurrencies, derivedAddress);
                continue;
            }
            for (Candidate candidate : eligible) {
                byContract.computeIfAbsent(candidate.contract, k -> new ArrayList<>()).add(candidate);
            }
        }
        return byContract;
    }

    private List<String> effectiveContracts() {
        List<String> source = sweepProperties.getTokenWhitelist().isEmpty()
                ? new ArrayList<>(depositProperties.getTokenSymbols().keySet())
                : sweepProperties.getTokenWhitelist();
        List<String> result = new ArrayList<>();
        for (String contract : source) {
            if (contract != null && !contract.isBlank()) {
                String lower = contract.trim().toLowerCase(Locale.ROOT);
                if (!result.contains(lower)) {
                    result.add(lower);
                }
            }
        }
        return result;
    }

    // ------------------------------------------------------------------
    // 发送
    // ------------------------------------------------------------------

    private void execute(Candidate candidate, String batchNo, long chainId,
                         String toAddress, GasEstimateService gasEstimate) {
        SweepItem item = new SweepItem();
        item.setBatchNo(batchNo);
        item.setChainId(chainId);
        item.setCurrency(tokenMetadataService.symbol(candidate.contract));
        item.setContractAddress(candidate.contract);
        item.setFromAddress(candidate.fromAddress);
        item.setToAddress(toAddress);
        item.setAmount(candidate.displayAmount.toPlainString());
        item.setRawAmount(candidate.rawAmount.toString());
        item.setStatus(SweepConsts.ItemStatus.INIT);

        BigInteger nonce = null;
        try {
            BigInteger gasPrice = gasEstimate.currentGasPrice();
            String data = TransactionSigner.encodeErc20Transfer(
                    candidate.contract, toAddress, candidate.rawAmount);
            BigInteger gasLimit = gasEstimate.estimateGasLimit(
                    candidate.fromAddress, candidate.contract, data);

            BigInteger sourceBalance = chainService.getBalance(candidate.fromAddress).wei();
            BigInteger gasCost = gasLimit.multiply(gasPrice);
            if (sourceBalance.compareTo(gasCost) < 0) {
                item.setStatus(SweepConsts.ItemStatus.FAILED);
                item.setErrorMessage("来源地址 ETH 不足支付 gas: balance=" + sourceBalance
                        + ", gasCost=" + gasCost);
                sweepItemMapper.insert(item);
                return;
            }

            nonce = sweepNonceService.allocateNext(chainId, candidate.fromAddress);
            String rawTx = TransactionSigner.sign(
                    TransactionSigner.buildErc20Transfer(nonce, gasPrice, gasLimit,
                            candidate.contract, data),
                    chainId, candidate.credentials);
            item.setNonce(nonce);
            item.setGasPrice(gasPrice.toString());
            item.setGasLimit(gasLimit.longValue());
            item.setRawTx(rawTx);
            sweepItemMapper.insert(item);
            sendItem(item, rawTx, chainId);
        } catch (Exception e) {
            if (nonce != null) {
                // 已分配 nonce 但交易未发出：回拨，避免空洞
                try {
                    sweepNonceService.reallocateAfterReject(chainId, candidate.fromAddress);
                } catch (Exception reallocateError) {
                    e.addSuppressed(reallocateError);
                }
            }
            item.setStatus(SweepConsts.ItemStatus.FAILED);
            item.setErrorMessage(truncate("归集构建/估算失败: " + e.getMessage()));
            if (item.getId() == null) {
                try {
                    sweepItemMapper.insert(item);
                } catch (Exception insertError) {
                    log.error("[sweep] 失败明细落库失败 batch={} from={}: {}",
                            batchNo, candidate.fromAddress, insertError.getMessage());
                }
            } else {
                sweepItemMapper.markFailed(item.getId(), item.getErrorMessage());
            }
            log.warn("[sweep] 明细构建失败 batch={} from={}: {}",
                    batchNo, candidate.fromAddress, e.getMessage());
        }
    }

    private void sendItem(SweepItem item, String rawTx, long chainId) {
        transactionSendLimiter.acquire();
        EthSendTransaction response;
        try {
            response = web3j.ethSendRawTransaction(rawTx).send();
        } catch (Exception e) {
            // 网络不确定：保留 INIT + raw_tx，下一轮原样重发
            log.warn("[sweep] 广播结果不确定，保持 INIT batch={} from={}: {}",
                    item.getBatchNo(), item.getFromAddress(), e.getMessage());
            return;
        }

        if (response.hasError()) {
            String reason = response.getError().getMessage();
            if (isAlreadyKnown(reason)) {
                String txHash = Hash.sha3(rawTx);
                sweepItemMapper.markBroadcast(item.getId(), txHash);
                log.warn("[sweep] 节点报 already known，按已广播接管 batch={} from={} tx={}",
                        item.getBatchNo(), item.getFromAddress(), txHash);
                return;
            }
            String error = truncate(reason);
            sweepItemMapper.markFailed(item.getId(), error);
            sweepNonceService.reallocateAfterReject(chainId, item.getFromAddress());
            log.warn("[sweep] 广播被节点拒绝 batch={} from={} reason={}",
                    item.getBatchNo(), item.getFromAddress(), reason);
            return;
        }

        String txHash = response.getTransactionHash();
        if (txHash == null || txHash.isBlank()) {
            log.error("[sweep] 广播成功但返回空 hash，保持 INIT batch={} from={}",
                    item.getBatchNo(), item.getFromAddress());
            return;
        }
        sweepItemMapper.markBroadcast(item.getId(), txHash);
        log.info("[sweep] 归集广播成功 batch={} from={} tx={} rawAmount={}",
                item.getBatchNo(), item.getFromAddress(), txHash, item.getRawAmount());
    }

    private void retryInitItems(long chainId) {
        int batch = Math.max(1, sweepProperties.getTrackBatchSize());
        List<SweepItem> inits = sweepItemMapper.selectInitWithRawTx(batch);
        for (SweepItem item : inits) {
            try {
                transactionSendLimiter.acquire();
                EthSendTransaction response = web3j.ethSendRawTransaction(item.getRawTx()).send();
                if (response.hasError()) {
                    String reason = response.getError().getMessage();
                    if (isAlreadyKnown(reason)) {
                        sweepItemMapper.markBroadcast(item.getId(), Hash.sha3(item.getRawTx()));
                    } else {
                        sweepItemMapper.markFailed(item.getId(), truncate(reason));
                        sweepNonceService.reallocateAfterReject(chainId, item.getFromAddress());
                    }
                    continue;
                }
                String txHash = response.getTransactionHash();
                if (txHash != null && !txHash.isBlank()) {
                    sweepItemMapper.markBroadcast(item.getId(), txHash);
                    log.info("[sweep] INIT 重发成功 itemId={} tx={}", item.getId(), txHash);
                }
            } catch (Exception e) {
                log.warn("[sweep] INIT 重发结果不确定，保持 INIT itemId={}: {}",
                        item.getId(), e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------
    // 批次状态
    // ------------------------------------------------------------------

    /** 按明细状态重算批次：全部成功 SUCCESS、全失败 FAILED、混合 PARTIAL、有在途 SENT */
    @Override
    public void refreshBatchStatus(String batchNo) {
        List<SweepItem> items = sweepItemMapper.selectByBatchNo(batchNo);
        if (items.isEmpty()) {
            sweepBatchMapper.updateStatus(batchNo, SweepConsts.BatchStatus.INIT, null);
            return;
        }
        int success = 0;
        int failed = 0;
        int unresolved = 0;
        for (SweepItem item : items) {
            if (SweepConsts.ItemStatus.SUCCESS.equals(item.getStatus())) {
                success++;
            } else if (SweepConsts.ItemStatus.FAILED.equals(item.getStatus())) {
                failed++;
            } else {
                unresolved++;
            }
        }
        String status;
        if (unresolved > 0) {
            status = SweepConsts.BatchStatus.SENT;
        } else if (failed == 0) {
            status = SweepConsts.BatchStatus.SUCCESS;
        } else if (success == 0) {
            status = SweepConsts.BatchStatus.FAILED;
        } else {
            status = SweepConsts.BatchStatus.PARTIAL;
        }
        String error = failed > 0 ? "failed=" + failed + "/" + items.size() : null;
        sweepBatchMapper.updateStatus(batchNo, status, error);
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static String nextBatchNo() {
        return SweepConsts.BATCH_NO_PREFIX + NO_TIME.format(LocalDateTime.now())
                + String.format("%016x", ThreadLocalRandom.current().nextLong());
    }

    private static boolean isAlreadyKnown(String message) {
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("already known")
                || lower.contains("known transaction")
                || lower.contains("alreadyknown");
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= ERROR_MESSAGE_MAX_LEN
                ? message : message.substring(0, ERROR_MESSAGE_MAX_LEN);
    }

    private static SweepRunResult result(String outcome, List<String> batchNos,
                                         int itemCount, String message) {
        return new SweepRunResult(outcome, batchNos, itemCount, message);
    }

    /** 发现阶段的候选：credentials 只驻留内存 */
    private record Candidate(String fromAddress,
                             Credentials credentials,
                             String contract,
                             BigInteger rawAmount,
                             BigDecimal displayAmount,
                             int decimals) {
    }
}