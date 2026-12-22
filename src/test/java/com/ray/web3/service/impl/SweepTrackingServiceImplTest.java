package com.ray.web3.service.impl;

import com.ray.web3.config.SweepProperties;
import com.ray.web3.mapper.SweepItemMapper;
import com.ray.web3.model.entity.SweepItem;
import com.ray.web3.service.ChainService;
import com.ray.web3.service.SweepService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.methods.response.EthGetTransactionReceipt;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 归集明细追踪单测（第 6 周 Day 5-6）
 */
@ExtendWith(MockitoExtension.class)
class SweepTrackingServiceImplTest {

    private static final String BATCH_NO = "SW202612210001";
    private static final String TX_HASH = "0xsweeptx";

    @Mock
    private Web3j web3j;
    @Mock
    private SweepItemMapper sweepItemMapper;
    @Mock
    private SweepService sweepService;
    @Mock
    private ChainService chainService;

    private SweepProperties sweepProperties;
    private SweepTrackingServiceImpl service;

    @BeforeEach
    void setUp() {
        sweepProperties = new SweepProperties();
        sweepProperties.setTrackBatchSize(100);
        sweepProperties.setTrackConfirmations(12);
        service = new SweepTrackingServiceImpl(web3j, sweepItemMapper, sweepService,
                chainService, sweepProperties);
    }

    @Test
    void 确认达标且成功应标记SUCCESS并刷新批次() throws Exception {
        when(sweepItemMapper.selectByStatus("BROADCAST", 100))
                .thenReturn(List.of(item()));
        stubReceipt(receipt("0x1", 100));
        when(chainService.latestBlockNumber()).thenReturn(BigInteger.valueOf(112));
        when(sweepItemMapper.markSuccess(1L)).thenReturn(1);

        assertThat(service.trackPendingItems()).isEqualTo(1);

        verify(sweepItemMapper).markSuccess(1L);
        verify(sweepService).refreshBatchStatus(BATCH_NO);
    }

    @Test
    void 确认达标且Revert应标记FAILED并刷新批次() throws Exception {
        when(sweepItemMapper.selectByStatus("BROADCAST", 100))
                .thenReturn(List.of(item()));
        stubReceipt(receipt("0x0", 100));
        when(chainService.latestBlockNumber()).thenReturn(BigInteger.valueOf(112));
        when(sweepItemMapper.markFailed(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(1);

        assertThat(service.trackPendingItems()).isEqualTo(1);

        verify(sweepItemMapper).markFailed(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.anyString());
        verify(sweepService).refreshBatchStatus(BATCH_NO);
    }

    @Test
    void 确认不足只心跳不落终态() throws Exception {
        when(sweepItemMapper.selectByStatus("BROADCAST", 100))
                .thenReturn(List.of(item()));
        stubReceipt(receipt("0x1", 100));
        when(chainService.latestBlockNumber()).thenReturn(BigInteger.valueOf(105));

        assertThat(service.trackPendingItems()).isZero();

        verify(sweepItemMapper).touchBroadcast(1L);
        verify(sweepItemMapper, never()).markSuccess(1L);
        verify(sweepService, never()).refreshBatchStatus(BATCH_NO);
    }

    @Test
    void 收据未出只心跳() throws Exception {
        when(sweepItemMapper.selectByStatus("BROADCAST", 100))
                .thenReturn(List.of(item()));
        @SuppressWarnings("unchecked")
        Request<?, EthGetTransactionReceipt> request = mock(Request.class);
        EthGetTransactionReceipt response = new EthGetTransactionReceipt();
        doReturn(request).when(web3j).ethGetTransactionReceipt(TX_HASH);
        doReturn(response).when(request).send();
        when(chainService.latestBlockNumber()).thenReturn(BigInteger.valueOf(112));

        assertThat(service.trackPendingItems()).isZero();

        verify(sweepItemMapper).touchBroadcast(1L);
        verify(sweepItemMapper, never()).markSuccess(1L);
    }

    @Test
    void 空批次直接返回() {
        when(sweepItemMapper.selectByStatus("BROADCAST", 100)).thenReturn(List.of());

        assertThat(service.trackPendingItems()).isZero();
        verifyNoInteractions(web3j);
    }

    private void stubReceipt(TransactionReceipt receipt) throws Exception {
        @SuppressWarnings("unchecked")
        Request<?, EthGetTransactionReceipt> request = mock(Request.class);
        EthGetTransactionReceipt response = new EthGetTransactionReceipt();
        response.setResult(receipt);
        doReturn(request).when(web3j).ethGetTransactionReceipt(TX_HASH);
        doReturn(response).when(request).send();
    }

    private static SweepItem item() {
        SweepItem item = new SweepItem();
        item.setId(1L);
        item.setBatchNo(BATCH_NO);
        item.setTxHash(TX_HASH);
        item.setStatus("BROADCAST");
        return item;
    }

    private static TransactionReceipt receipt(String status, long blockNumber) {
        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus(status);
        receipt.setBlockNumber(Numeric.encodeQuantity(BigInteger.valueOf(blockNumber)));
        return receipt;
    }
}