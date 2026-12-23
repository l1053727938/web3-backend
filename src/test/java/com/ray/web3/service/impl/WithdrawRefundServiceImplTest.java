package com.ray.web3.service.impl;

import com.ray.web3.config.WithdrawProperties;
import com.ray.web3.mapper.WithdrawRecordMapper;
import com.ray.web3.model.entity.LedgerEntry;
import com.ray.web3.model.entity.WithdrawRecord;
import com.ray.web3.service.LedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 提币失败补偿单测（第 4 周 Day 3-4）
 * <p>
 * 锁死“补偿成功才置 REFUNDED”：账本调用失败时状态必须保持 NONE，否则下一轮不会再重试，
 * 用户冻结资金会永久卡住。
 */
@ExtendWith(MockitoExtension.class)
class WithdrawRefundServiceImplTest {

    @Mock
    private WithdrawRecordMapper withdrawRecordMapper;
    @Mock
    private LedgerService ledgerService;

    private WithdrawRefundServiceImpl service;

    @BeforeEach
    void setUp() {
        WithdrawProperties properties = new WithdrawProperties();
        properties.setRefundBatchSize(100);
        service = new WithdrawRefundServiceImpl(withdrawRecordMapper, ledgerService, properties);
    }

    @Test
    void 补偿成功应标记REFUNDED_无冻结分录也算处理完成() {
        when(withdrawRecordMapper.selectUnrefundedTerminal(100)).thenReturn(List.of(
                withdraw("WD1"), withdraw("WD2")));
        when(ledgerService.refundWithdrawFreeze("WD1")).thenReturn(entry("LE1"));
        when(ledgerService.refundWithdrawFreeze("WD2")).thenReturn(null);
        when(ledgerService.refundWithdrawFee("WD1")).thenReturn(entry("LE1-REV"));
        when(ledgerService.refundWithdrawFee("WD2")).thenReturn(null);

        int refunded = service.refundTerminalWithdrawals();

        assertThat(refunded).isEqualTo(2);
        verify(ledgerService).refundWithdrawFee("WD1");
        verify(ledgerService).refundWithdrawFee("WD2");
        verify(withdrawRecordMapper).markRefunded("WD1");
        verify(withdrawRecordMapper).markRefunded("WD2");
    }

    /** 第 7 周 Day 1-2：解冻成功但手续费冲正失败时不能置 REFUNDED，否则手续费永远退不回 */
    @Test
    void 手续费冲正失败应保留待重试不标记REFUNDED() {
        when(withdrawRecordMapper.selectUnrefundedTerminal(100))
                .thenReturn(List.of(withdraw("WD5")));
        when(ledgerService.refundWithdrawFreeze("WD5")).thenReturn(entry("LE5"));
        when(ledgerService.refundWithdrawFee("WD5"))
                .thenThrow(new IllegalStateException("fee reverse failed"));

        int refunded = service.refundTerminalWithdrawals();

        assertThat(refunded).isZero();
        verify(withdrawRecordMapper, never()).markRefunded("WD5");
    }

    @Test
    void 账本失败应保留待重试不标记REFUNDED() {
        when(withdrawRecordMapper.selectUnrefundedTerminal(100))
                .thenReturn(List.of(withdraw("WD3")));
        when(ledgerService.refundWithdrawFreeze("WD3"))
                .thenThrow(new IllegalStateException("ledger down"));

        int refunded = service.refundTerminalWithdrawals();

        assertThat(refunded).isZero();
        verify(withdrawRecordMapper, never()).markRefunded("WD3");
    }

    @Test
    void 无待补偿记录时直接返回() {
        when(withdrawRecordMapper.selectUnrefundedTerminal(100)).thenReturn(List.of());

        assertThat(service.refundTerminalWithdrawals()).isZero();
        verifyNoInteractions(ledgerService);
    }

    @Test
    void REPLACED终态也应解冻并标记REFUNDED() {
        when(withdrawRecordMapper.selectUnrefundedTerminal(100))
                .thenReturn(List.of(withdraw("WD4", "REPLACED")));
        when(ledgerService.refundWithdrawFreeze("WD4")).thenReturn(entry("LE4"));

        int refunded = service.refundTerminalWithdrawals();

        assertThat(refunded).isEqualTo(1);
        verify(ledgerService).refundWithdrawFreeze("WD4");
        verify(withdrawRecordMapper).markRefunded("WD4");
    }

    private static WithdrawRecord withdraw(String withdrawNo) {
        return withdraw(withdrawNo, "FAILED");
    }

    private static WithdrawRecord withdraw(String withdrawNo, String status) {
        WithdrawRecord record = new WithdrawRecord();
        record.setWithdrawNo(withdrawNo);
        record.setStatus(status);
        record.setRefundStatus("NONE");
        return record;
    }

    private static LedgerEntry entry(String entryNo) {
        LedgerEntry entry = new LedgerEntry();
        entry.setEntryNo(entryNo);
        return entry;
    }
}
