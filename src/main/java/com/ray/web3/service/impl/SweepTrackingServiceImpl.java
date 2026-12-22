package com.ray.web3.service.impl;

import com.ray.web3.config.SweepProperties;
import com.ray.web3.consts.SweepConsts;
import com.ray.web3.mapper.SweepItemMapper;
import com.ray.web3.model.entity.SweepItem;
import com.ray.web3.service.ChainService;
import com.ray.web3.service.SweepService;
import com.ray.web3.service.SweepTrackingService;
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
 * 归集明细追踪实现（第 6 周 Day 5-6）
 * <p>
 * 收据/确认数口径与提币/补充追踪一致；终态后重算批次 SUCCESS/PARTIAL/FAILED。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SweepTrackingServiceImpl implements SweepTrackingService {

    private static final int ERROR_MESSAGE_MAX_LEN = 512;

    private final Web3j web3j;
    private final SweepItemMapper sweepItemMapper;
    private final SweepService sweepService;
    private final ChainService chainService;
    private final SweepProperties sweepProperties;

    @Override
    public int trackPendingItems() {
        int batchSize = Math.max(1, sweepProperties.getTrackBatchSize());
        List<SweepItem> batch = sweepItemMapper.selectByStatus(
                SweepConsts.ItemStatus.BROADCAST, batchSize);
        if (batch.isEmpty()) {
            return 0;
        }
        BigInteger latest = sweepProperties.getTrackConfirmations() > 0
                ? safeLatestBlock() : null;
        int transitions = 0;
        for (SweepItem item : batch) {
            try {
                int changed = trackOne(item, latest, sweepProperties.getTrackConfirmations());
                if (changed > 0) {
                    transitions += changed;
                    sweepService.refreshBatchStatus(item.getBatchNo());
                }
            } catch (Exception e) {
                log.warn("[sweep-track] 单笔追踪异常，保持 BROADCAST itemId={} : {}",
                        item.getId(), e.getMessage());
            }
        }
        return transitions;
    }

    private int trackOne(SweepItem item, BigInteger latest, long requiredConfirmations) throws Exception {
        String txHash = item.getTxHash();
        if (txHash == null || txHash.isBlank()) {
            log.warn("[sweep-track] BROADCAST 明细缺 txHash，跳过 itemId={}", item.getId());
            return 0;
        }
        EthGetTransactionReceipt response = web3j.ethGetTransactionReceipt(txHash).send();
        if (response.hasError()) {
            sweepItemMapper.touchBroadcast(item.getId());
            return 0;
        }
        Optional<TransactionReceipt> receiptOpt = response.getTransactionReceipt();
        if (receiptOpt.isEmpty()) {
            sweepItemMapper.touchBroadcast(item.getId());
            return 0;
        }
        TransactionReceipt receipt = receiptOpt.get();
        if (!confirmationsSettled(receipt, latest, requiredConfirmations)) {
            sweepItemMapper.touchBroadcast(item.getId());
            return 0;
        }
        if (!receipt.isStatusOK()) {
            int updated = sweepItemMapper.markFailed(item.getId(),
                    truncate("归集交易上链失败 status=0x0 tx=" + txHash));
            if (updated > 0) {
                log.warn("[sweep-track] 归集 Revert → FAILED itemId={} tx={}", item.getId(), txHash);
            }
            return updated > 0 ? 1 : 0;
        }
        int updated = sweepItemMapper.markSuccess(item.getId());
        if (updated > 0) {
            log.info("[sweep-track] 归集确认达标 → SUCCESS itemId={} tx={}", item.getId(), txHash);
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
            log.warn("[sweep-track] 查询最新区块失败，本轮按确认不足处理: {}", e.getMessage());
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