package com.ray.web3.service.impl;

import com.ray.web3.config.GasProperties;
import com.ray.web3.config.InfuraProperties;
import com.ray.web3.consts.GasRefillConsts;
import com.ray.web3.mapper.GasRefillTxMapper;
import com.ray.web3.model.entity.GasRefillTx;
import com.ray.web3.model.vo.GasRefillResult;
import com.ray.web3.model.vo.GasWaterLevelVO;
import com.ray.web3.service.ChainService;
import com.ray.web3.service.GasInsightService;
import com.ray.web3.service.GasRefillNonceService;
import com.ray.web3.service.GasRefillService;
import com.ray.web3.util.TransactionSendLimiter;
import com.ray.web3.util.TransactionSigner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Hash;
import org.web3j.crypto.RawTransaction;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.methods.response.EthSendTransaction;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Gas 水位补充实现（第 6 周 Day 3-4）
 * <p>
 * 顺序：重试 INIT 裸交易 → 在途检查 → 水位判断 → 归集余额校验 → 独立 nonce → 签名 →
 * 落 INIT → 限流发送 → BROADCAST/FAILED。
 * <p>
 * 安全边界：
 * <ul>
 *   <li>nonce 走 {@code gas_refill_nonce}，与提币 {@code wallet_nonce} 零共享；</li>
 *   <li>hash 只写 {@code gas_refill_tx}，本类不依赖 {@code WithdrawRecordMapper}；</li>
 *   <li>网络异常保留 INIT + raw_tx，下一轮原样重发，不换 nonce；</li>
 *   <li>所有发送前都过 {@link TransactionSendLimiter}。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GasRefillServiceImpl implements GasRefillService {

    private static final DateTimeFormatter NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final int ERROR_MESSAGE_MAX_LEN = 512;

    private final GasProperties gasProperties;
    private final ObjectProvider<GasInsightService> gasInsightService;
    private final ChainService chainService;
    private final GasRefillTxMapper gasRefillTxMapper;
    private final GasRefillNonceService gasRefillNonceService;
    private final Web3j web3j;
    private final InfuraProperties infuraProperties;
    private final TransactionSendLimiter transactionSendLimiter;

    @Override
    public GasRefillResult runOnce() {
        GasProperties.Refill config = gasProperties.getRefill();
        if (!config.isEnabled()) {
            return result("DISABLED", null, null, null, null, "web3.gas.refill.enabled=false");
        }
        String sourceKey = config.getFromPrivateKey();
        if (sourceKey == null || sourceKey.isBlank()) {
            return result("CONFIG_ERROR", null, null, null, null,
                    "未配置 web3.gas.refill.from-private-key");
        }

        Credentials sourceCredentials;
        String sourceAddress;
        try {
            sourceCredentials = TransactionSigner.credentialsOf(sourceKey);
            sourceAddress = TransactionSigner.addressOf(sourceCredentials);
        } catch (RuntimeException e) {
            return result("CONFIG_ERROR", null, null, null, null,
                    "归集账户私钥非法: " + e.getMessage());
        }
        long chainId = infuraProperties.getChainId();

        // 1) 先重试上次网络不确定的 INIT：原样重发已签名交易，不换 nonce
        retryInitRows(config, sourceAddress, chainId);

        // 2) 已有在途补充则本轮不重复发，防一次缺口转两笔
        if (gasRefillTxMapper.countInFlight() > 0) {
            log.info("[gas-refill] 已有在途补充，本轮跳过");
            return result("IN_FLIGHT", null, null, null, null, "存在 INIT/BROADCAST 补充交易");
        }

        GasInsightService insight = gasInsightService.getIfAvailable();
        if (insight == null) {
            return result("DISABLED", null, null, null, null,
                    "提币未启用（web3.withdraw.enabled=false），无法获取热钱包水位");
        }
        GasWaterLevelVO level = insight.waterLevel();
        if (level.address().equalsIgnoreCase(sourceAddress)) {
            return result("CONFIG_ERROR", null, null, null, level.deficitWei(),
                    "归集账户与热钱包是同一地址，拒绝自转");
        }
        if (!level.needsTopUp()) {
            return result("NO_DEFICIT", null, null, null, level.deficitWei(), "热钱包余额已达水位");
        }

        BigInteger gasPrice = level.gasPriceWei();
        BigInteger deficit = level.deficitWei();
        if (gasPrice == null || gasPrice.signum() <= 0) {
            return result("CONFIG_ERROR", null, null, null, deficit, "gasPrice 非法: " + gasPrice);
        }
        long gasLimit = config.getGasLimit() > 0
                ? config.getGasLimit() : GasRefillConsts.NATIVE_TRANSFER_GAS_LIMIT;
        BigInteger gasCost = gasPrice.multiply(BigInteger.valueOf(gasLimit));

        BigInteger sourceBalance = chainService.getBalance(sourceAddress).wei();
        BigInteger maxSpendable = sourceBalance.subtract(gasCost);
        if (maxSpendable.signum() <= 0) {
            return result("SOURCE_INSUFFICIENT", null, null, null, deficit,
                    "归集账户余额不足以覆盖补充金额+gas: balance=" + sourceBalance
                            + ", gasCost=" + gasCost);
        }

        BigInteger amount = deficit.min(config.getMaxTopUpWei()).min(maxSpendable);
        if (amount.compareTo(config.getMinTopUpWei()) < 0) {
            return result("SKIPPED", null, null, amount, deficit,
                    "可补充金额小于最小补充额: amount=" + amount
                            + ", minTopUp=" + config.getMinTopUpWei());
        }

        BigInteger nonce = gasRefillNonceService.allocateNext(chainId, sourceAddress);
        RawTransaction rawTransaction = TransactionSigner.buildNativeTransfer(
                nonce, gasPrice, BigInteger.valueOf(gasLimit), level.address(), amount);
        String rawTx = TransactionSigner.sign(rawTransaction, chainId, sourceCredentials);

        GasRefillTx tx = buildRecord(chainId, sourceAddress, level.address(),
                amount, gasPrice, gasLimit, nonce, rawTx);
        try {
            gasRefillTxMapper.insert(tx);
        } catch (RuntimeException e) {
            // 记录没落库就不能广播；回拨独立 nonce，避免空洞
            gasRefillNonceService.reallocateAfterReject(chainId, sourceAddress);
            throw new IllegalStateException("gas_refill_tx 落库失败，未广播: " + e.getMessage(), e);
        }

        return sendRefill(tx, rawTx, chainId, deficit);
    }

    @Override
    public GasRefillTx query(String refillNo) {
        GasRefillTx tx = gasRefillTxMapper.selectByRefillNo(refillNo);
        if (tx == null) {
            throw new IllegalArgumentException("补充交易不存在: " + refillNo);
        }
        return tx;
    }

    /**
     * 重发 INIT + raw_tx：网络不确定时交易可能已进内存池，原样重发同一笔是安全的；
     * 节点明确拒绝才判 FAILED 并回拨 nonce。
     */
    private void retryInitRows(GasProperties.Refill config, String sourceAddress, long chainId) {
        int batch = Math.max(1, config.getTrackBatchSize());
        List<GasRefillTx> inits = gasRefillTxMapper.selectInitWithRawTx(batch);
        for (GasRefillTx tx : inits) {
            try {
                transactionSendLimiter.acquire();
                EthSendTransaction response = web3j.ethSendRawTransaction(tx.getRawTx()).send();
                if (response.hasError()) {
                    String reason = response.getError().getMessage();
                    if (isAlreadyKnown(reason)) {
                        gasRefillTxMapper.markBroadcast(tx.getRefillNo(), Hash.sha3(tx.getRawTx()));
                        log.warn("[gas-refill] INIT 重发命中 already known，按已广播接管 refillNo={}",
                                tx.getRefillNo());
                    } else {
                        gasRefillTxMapper.markFailed(tx.getRefillNo(), truncate(reason));
                        gasRefillNonceService.reallocateAfterReject(chainId, sourceAddress);
                        log.warn("[gas-refill] INIT 重发被节点拒绝 refillNo={} reason={}",
                                tx.getRefillNo(), reason);
                    }
                    continue;
                }
                String txHash = response.getTransactionHash();
                if (txHash == null || txHash.isBlank()) {
                    log.error("[gas-refill] INIT 重发成功但返回空 hash，保持 INIT refillNo={}",
                            tx.getRefillNo());
                    continue;
                }
                gasRefillTxMapper.markBroadcast(tx.getRefillNo(), txHash);
                log.info("[gas-refill] INIT 重发成功 refillNo={} tx={}", tx.getRefillNo(), txHash);
            } catch (Exception e) {
                // 网络仍不确定：保持 INIT，下一轮再重发同一笔
                log.warn("[gas-refill] INIT 重发结果不确定，保持 INIT refillNo={} : {}",
                        tx.getRefillNo(), e.getMessage());
            }
        }
    }

    private GasRefillResult sendRefill(GasRefillTx tx, String rawTx, long chainId, BigInteger deficit) {
        transactionSendLimiter.acquire();
        EthSendTransaction response;
        try {
            response = web3j.ethSendRawTransaction(rawTx).send();
        } catch (Exception e) {
            // 网络/超时：交易可能已进池，保留 INIT + raw_tx，下一轮原样重发
            String msg = "补充交易广播结果不确定，保留 INIT: " + e.getMessage();
            log.error("[gas-refill] {} refillNo={}", msg, tx.getRefillNo());
            return result("INIT_PENDING", tx.getRefillNo(), null,
                    new BigInteger(tx.getAmountWei()), deficit, msg);
        }

        if (response.hasError()) {
            String reason = response.getError().getMessage();
            if (isAlreadyKnown(reason)) {
                String txHash = Hash.sha3(rawTx);
                gasRefillTxMapper.markBroadcast(tx.getRefillNo(), txHash);
                log.warn("[gas-refill] 节点报 already known，按已广播接管 refillNo={} tx={}",
                        tx.getRefillNo(), txHash);
                return result("BROADCAST", tx.getRefillNo(), txHash,
                        new BigInteger(tx.getAmountWei()), deficit, "already known");
            }
            gasRefillTxMapper.markFailed(tx.getRefillNo(), truncate(reason));
            gasRefillNonceService.reallocateAfterReject(chainId, tx.getFromAddress());
            log.warn("[gas-refill] 广播被节点拒绝 refillNo={} reason={}", tx.getRefillNo(), reason);
            return result("FAILED", tx.getRefillNo(), null,
                    new BigInteger(tx.getAmountWei()), deficit, "节点拒绝: " + reason);
        }

        String txHash = response.getTransactionHash();
        if (txHash == null || txHash.isBlank()) {
            log.error("[gas-refill] 广播成功但返回空 hash，保持 INIT refillNo={}", tx.getRefillNo());
            return result("INIT_PENDING", tx.getRefillNo(), null,
                    new BigInteger(tx.getAmountWei()), deficit, "广播成功但节点未返回 hash");
        }
        int updated = gasRefillTxMapper.markBroadcast(tx.getRefillNo(), txHash);
        if (updated == 0) {
            log.error("[gas-refill] 广播成功但回填 0 行（状态被并发推进），需人工核对 refillNo={} tx={}",
                    tx.getRefillNo(), txHash);
        }
        log.info("[gas-refill] 补充广播成功 refillNo={} tx={} amountWei={} nonce={}",
                tx.getRefillNo(), txHash, tx.getAmountWei(), tx.getNonce());
        return result("BROADCAST", tx.getRefillNo(), txHash,
                new BigInteger(tx.getAmountWei()), deficit, "已广播");
    }

    private GasRefillTx buildRecord(long chainId, String fromAddress, String toAddress,
                                    BigInteger amount, BigInteger gasPrice, long gasLimit,
                                    BigInteger nonce, String rawTx) {
        GasRefillTx tx = new GasRefillTx();
        tx.setRefillNo(nextRefillNo());
        tx.setChainId(chainId);
        tx.setFromAddress(fromAddress);
        tx.setToAddress(toAddress);
        tx.setAmountWei(amount.toString());
        tx.setGasPrice(gasPrice.toString());
        tx.setGasLimit(gasLimit);
        tx.setNonce(nonce);
        tx.setRawTx(rawTx);
        tx.setStatus(GasRefillConsts.Status.INIT);
        return tx;
    }

    private static String nextRefillNo() {
        return GasRefillConsts.REFILL_NO_PREFIX + NO_TIME.format(LocalDateTime.now())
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

    private static GasRefillResult result(String outcome, String refillNo, String txHash,
                                          BigInteger amountWei, BigInteger deficitWei,
                                          String message) {
        Objects.requireNonNull(outcome, "outcome");
        return new GasRefillResult(outcome, refillNo, txHash, amountWei, deficitWei, message);
    }
}