package com.ray.web3.service.impl;

import com.ray.web3.config.DepositConsumerProperties;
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
 * 提币成功结算单测（第 5 周：提币冻结链路）
 * <p>
 * 锁死“先账本结算、成功后才置 SETTLED”：账本失败必须保留 NONE，否则冻结余额永远不会被扣减。
 */
@ExtendWith(MockitoExtension.class)
class WithdrawSettlementServiceImplTest {

    @Mock
    private WithdrawRecordMapper withdrawRecordMapper;
    @Mock
    private LedgerService ledgerService;

    private WithdrawSettlementServiceImpl service;

    @BeforeEach
    void setUp() {
        WithdrawProperties properties = new WithdrawProperties();
        properties.setSettleBatchSize(100);
        DepositConsumerProperties consumerProperties = new DepositConsumerProperties();
        consumerProperties.setPlatformLiabilityAccountId(900101L);
        service = new WithdrawSettlementServiceImpl(withdrawRecordMapper, ledgerService,
                properties, consumerProperties);
    }

    @Test
    void 结算成功应标记SETTLED() {
        when(withdrawRecordMapper.selectSucceededUnsettled(100))
                .thenReturn(List.of(success("WD1")));
        when(ledgerService.settleWithdraw("WD1", 900101L)).thenReturn(entry("LE1"));

        int settled = service.settleSucceededWithdrawals();

        assertThat(settled).isEqualTo(1);
        verify(withdrawRecordMapper).markSettled("WD1");
    }

    @Test
    void 无冻结分录返回null也应标记SETTLED() {
        when(withdrawRecordMapper.selectSucceededUnsettled(100))
                .thenReturn(List.of(success("WD2")));
        when(ledgerService.settleWithdraw("WD2", 900101L)).thenReturn(null);

        assertThat(service.settleSucceededWithdrawals()).isEqualTo(1);
        verify(withdrawRecordMapper).markSettled("WD2");
    }

    @Test
    void 账本失败应保留待重试() {
        when(withdrawRecordMapper.selectSucceededUnsettled(100))
                .thenReturn(List.of(success("WD3")));
        when(ledgerService.settleWithdraw("WD3", 900101L))
                .thenThrow(new IllegalStateException("ledger down"));

        assertThat(service.settleSucceededWithdrawals()).isZero();
        verify(withdrawRecordMapper, never()).markSettled("WD3");
    }

    @Test
    void 无待结算记录时直接返回() {
        when(withdrawRecordMapper.selectSucceededUnsettled(100)).thenReturn(List.of());

        assertThat(service.settleSucceededWithdrawals()).isZero();
        verifyNoInteractions(ledgerService);
    }

    private static WithdrawRecord success(String withdrawNo) {
        WithdrawRecord record = new WithdrawRecord();
        record.setWithdrawNo(withdrawNo);
        record.setStatus("SUCCESS");
        record.setSettleStatus("NONE");
        return record;
    }

    private static LedgerEntry entry(String entryNo) {
        LedgerEntry entry = new LedgerEntry();
        entry.setEntryNo(entryNo);
        return entry;
    }
}