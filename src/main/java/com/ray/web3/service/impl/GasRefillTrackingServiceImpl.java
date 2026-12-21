package com.ray.web3.service.impl;

import com.ray.web3.config.GasProperties;
import com.ray.web3.consts.GasRefillConsts;
import com.ray.web3.mapper.GasRefillTxMapper;
import com.ray.web3.model.entity.GasRefillTx;
import com.ray.web3.service.ChainService;
import com.ray.web3.service.GasRefillTrackingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.methods.response.EthGetTransactionReceipt;
import org.web3j.protocol.core.methods.response.TransactionReceipt;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

/**
 * Gas 补充交易追踪实现（第 6 周 Day 3-4）
 * <p>
 * 与 {@code WithdrawTrackingServiceImpl} 同款收据/确认数口径，但只操作 {@code gas_refill_tx}，
 * 且失败直接落 FAILED（平台 gas 内部交易，不涉及用户解冻/退款，不需要对称门槛那么严格；
 * 仍保留确认数门槛，防浅块 Revert 误判）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GasRefillTrackingServiceImpl implements GasRefillTrackingService {

    /** error_message 列宽 512 */
    private static final int ERROR_MESSAGE_MAX_LEN = 512;

    private final Web3j web3j;
    private final GasRefillTxMapper gasRefillTxMapper;
    private final ChainService chainService;
    private final GasProperties gasProperties;

    @Override
    public int trackPendingBroadcasts() {
        GasProperties.Refill config = gasProperties.getRefill();
        int batchSize = Math.max(1, config.getTrackBatchSize());
        List<GasRefillTx> batch = gasRefillTxMapper.selectByStatus(
                GasRefillConsts.Status.BROADCAST, batchSize);
        if (batch.isEmpty()) {
            return 0;
        }

        BigInteger latest = config.getTrackConfirmations() > 0 ? safeLatestBlock() : null;
        int transitions = 0;
        for (GasRefillTx tx : batch) {
            try {
                transitions += trackOne(tx, latest, config.getTrackConfirmations());
            } catch (Exception e) {
                // 单笔 RPC/解析失败不中断整批；心跳由 trackOne 内部尽量做
                log.warn("[gas-refill-track] 单笔追踪异常，保持 BROADCAST refillNo={} : {}",
                        tx.getRefillNo(), e.getMessage());
            }
        }
        return transitions;
    }

    private int trackOne(GasRefillTx tx, BigInteger latest, long requiredConfirmations) throws Exception {
        String txHash = tx.getTransactionHash();
        if (txHash == null || txHash.isBlank()) {
            log.warn("[gas-refill-track] BROADCAST 记录缺 txHash，跳过 refillNo={}", tx.getRefillNo());
            return 0;
        }

        EthGetTransactionReceipt response = web3j.ethGetTransactionReceipt(txHash).send();
        if (response.hasError()) {
            gasRefillTxMapper.touchBroadcast(tx.getRefillNo());
            log.warn("[gas-refill-track] 节点返回错误，保持 BROADCAST refillNo={} : {}",
                    tx.getRefillNo(), response.getError().getMessage());
            return 0;
        }
        Optional<TransactionReceipt> receiptOpt = response.getTransactionReceipt();
        if (receiptOpt.isEmpty()) {
            gasRefillTxMapper.touchBroadcast(tx.getRefillNo());
            return 0;
        }
        TransactionReceipt receipt = receiptOpt.get();
        if (!confirmationsSettled(receipt, latest, requiredConfirmations)) {
            gasRefillTxMapper.touchBroadcast(tx.getRefillNo());
            return 0;
        }

        if (!receipt.isStatusOK()) {
            int updated = gasRefillTxMapper.markFailed(tx.getRefillNo(),
                    truncate("补充交易上链失败 status=0x0 tx=" + txHash));
            if (updated > 0) {
                log.warn("[gas-refill-track] 补充交易 Revert → FAILED refillNo={} tx={}",
                        tx.getRefillNo(), txHash);
            }
            return updated > 0 ? 1 : 0;
        }

        int updated = gasRefillTxMapper.markSuccess(tx.getRefillNo());
        if (updated > 0) {
            log.info("[gas-refill-track] 补充交易确认达标 → SUCCESS refillNo={} tx={}",
                    tx.getRefillNo(), txHash);
        }
        return updated > 0 ? 1 : 0;
    }

    private boolean confirmationsSettled(TransactionReceipt receipt, BigInteger latest, long required) {
        if (required <= 0) {
            return true;
        }
        BigInteger minedBlock = receipt.getBlockNumber();
        if (minedBlock == null || latest == null) {
            return false;
        }
        long confirmations = latest.subtract(minedBlock).longValue() + 1;
        return confirmations >= required;
    }

    private BigInteger safeLatestBlock() {
        try {
            return chainService.latestBlockNumber();
        } catch (Exception e) {
            log.warn("[gas-refill-track] 查询最新区块失败，本轮按确认不足处理: {}", e.getMessage());
            return null;
        }
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= ERROR_MESSAGE_MAX_LEN
                ? message : message.substring(0, ERROR_MESSAGE_MAX_LEN);
    }
}