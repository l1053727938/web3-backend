package com.ray.web3.service.impl;

import com.ray.web3.config.DepositConsumerProperties;
import com.ray.web3.config.WithdrawProperties;
import com.ray.web3.mapper.WithdrawRecordMapper;
import com.ray.web3.model.entity.LedgerEntry;
import com.ray.web3.model.entity.WithdrawRecord;
import com.ray.web3.service.LedgerService;
import com.ray.web3.service.WithdrawSettlementService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 提币成功结算实现（第 5 周：提币冻结链路）
 * <p>
 * 顺序：账本结算成功后再置 SETTLED。反过来的话，一旦账本失败，记录再也不会被扫描，
 * 用户冻结余额就永久留在账上。
 * <p>
 * 幂等两层：扫描条件 {@code settle_status='NONE'}；账本 {@code (WITHDRAW, withdrawNo)}
 * 唯一键，重复结算只返回首次分录组。
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "web3.withdraw", name = "enabled", havingValue = "true")
public class WithdrawSettlementServiceImpl implements WithdrawSettlementService {

    private final WithdrawRecordMapper withdrawRecordMapper;
    private final LedgerService ledgerService;
    private final WithdrawProperties withdrawProperties;
    private final DepositConsumerProperties consumerProperties;

    @Override
    public int settleSucceededWithdrawals() {
        int batchSize = Math.max(1, withdrawProperties.getSettleBatchSize());
        List<WithdrawRecord> batch = withdrawRecordMapper.selectSucceededUnsettled(batchSize);
        if (batch.isEmpty()) {
            return 0;
        }
        long platformLiabilityAccountId = consumerProperties.getPlatformLiabilityAccountId();
        if (platformLiabilityAccountId <= 0) {
            throw new IllegalStateException(
                    "未配置 web3.deposit.consumer.platform-liability-account-id，无法结算提币");
        }

        int settled = 0;
        for (WithdrawRecord record : batch) {
            try {
                LedgerEntry entry = ledgerService.settleWithdraw(
                        record.getWithdrawNo(), platformLiabilityAccountId);
                withdrawRecordMapper.markSettled(record.getWithdrawNo());
                settled++;
                log.info("[withdraw-settle] 结算完成 withdrawNo={} ledgerEntry={}",
                        record.getWithdrawNo(),
                        entry == null ? "NONE(无冻结分录)" : entry.getEntryNo());
            } catch (Exception e) {
                // 保持 settle_status=NONE，下一轮重试；账本按 bizNo 幂等，不会重复扣减
                log.error("[withdraw-settle] 结算失败，保留待重试 withdrawNo={}: {}",
                        record.getWithdrawNo(), e.getMessage(), e);
            }
        }
        log.info("[withdraw-settle] 本轮待结算 {} 条，完成 {} 条", batch.size(), settled);
        return settled;
    }
}