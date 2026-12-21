package com.ray.web3.service.impl;

import com.ray.web3.config.GasProperties;
import com.ray.web3.mapper.GasRefillTxMapper;
import com.ray.web3.model.entity.GasRefillTx;
import com.ray.web3.service.ChainService;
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
 * Gas 补充交易追踪单测（第 6 周 Day 3-4）
 * <p>
 * 与提币追踪同款确认数口径：确认不足只心跳，不允许浅块 Revert 落 FAILED。
 */
@ExtendWith(MockitoExtension.class)
class GasRefillTrackingServiceImplTest {

    private static final String REFILL_NO = "GR202612210001";
    private static final String TX_HASH = "0xrefilltx";

    @Mock
    private Web3j web3j;
    @Mock
    private GasRefillTxMapper gasRefillTxMapper;
    @Mock
    private ChainService chainService;

    private GasProperties gasProperties;
    private GasRefillTrackingServiceImpl service;

    @BeforeEach
    void setUp() {
        gasProperties = new GasProperties();
        gasProperties.getRefill().setTrackBatchSize(100);
        gasProperties.getRefill().setTrackConfirmations(12);
        service = new GasRefillTrackingServiceImpl(web3j, gasRefillTxMapper, chainService, gasProperties);
    }

    @Test
    void 确认达标且成功应标记SUCCESS() throws Exception {
        when(gasRefillTxMapper.selectByStatus("BROADCAST", 100))
                .thenReturn(List.of(broadcast()));
        stubReceipt(receipt("0x1", 100));
        when(chainService.latestBlockNumber()).thenReturn(BigInteger.valueOf(112));
        when(gasRefillTxMapper.markSuccess(REFILL_NO)).thenReturn(1);

        assertThat(service.trackPendingBroadcasts()).isEqualTo(1);

        verify(gasRefillTxMapper).markSuccess(REFILL_NO);
        verify(gasRefillTxMapper, never()).markFailed(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void 确认达标且Revert应标记FAILED() throws Exception {
        when(gasRefillTxMapper.selectByStatus("BROADCAST", 100))
                .thenReturn(List.of(broadcast()));
        stubReceipt(receipt("0x0", 100));
        when(chainService.latestBlockNumber()).thenReturn(BigInteger.valueOf(112));
        when(gasRefillTxMapper.markFailed(org.mockito.ArgumentMatchers.eq(REFILL_NO),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(1);

        assertThat(service.trackPendingBroadcasts()).isEqualTo(1);

        verify(gasRefillTxMapper).markFailed(org.mockito.ArgumentMatchers.eq(REFILL_NO),
                org.mockito.ArgumentMatchers.anyString());
        verify(gasRefillTxMapper, never()).markSuccess(REFILL_NO);
    }

    @Test
    void 确认不足只心跳不落终态() throws Exception {
        when(gasRefillTxMapper.selectByStatus("BROADCAST", 100))
                .thenReturn(List.of(broadcast()));
        stubReceipt(receipt("0x1", 100));
        when(chainService.latestBlockNumber()).thenReturn(BigInteger.valueOf(105)); // 6 个确认

        assertThat(service.trackPendingBroadcasts()).isZero();

        verify(gasRefillTxMapper).touchBroadcast(REFILL_NO);
        verify(gasRefillTxMapper, never()).markSuccess(REFILL_NO);
        verify(gasRefillTxMapper, never()).markFailed(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void 收据未出只心跳() throws Exception {
        when(gasRefillTxMapper.selectByStatus("BROADCAST", 100))
                .thenReturn(List.of(broadcast()));
        @SuppressWarnings("unchecked")
        Request<?, EthGetTransactionReceipt> request = mock(Request.class);
        EthGetTransactionReceipt response = new EthGetTransactionReceipt();
        doReturn(request).when(web3j).ethGetTransactionReceipt(TX_HASH);
        doReturn(response).when(request).send();
        when(chainService.latestBlockNumber()).thenReturn(BigInteger.valueOf(112));

        assertThat(service.trackPendingBroadcasts()).isZero();

        verify(gasRefillTxMapper).touchBroadcast(REFILL_NO);
        verify(gasRefillTxMapper, never()).markSuccess(REFILL_NO);
    }

    @Test
    void 空批次直接返回() {
        when(gasRefillTxMapper.selectByStatus("BROADCAST", 100)).thenReturn(List.of());

        assertThat(service.trackPendingBroadcasts()).isZero();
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

    private static GasRefillTx broadcast() {
        GasRefillTx tx = new GasRefillTx();
        tx.setRefillNo(REFILL_NO);
        tx.setTransactionHash(TX_HASH);
        tx.setStatus("BROADCAST");
        return tx;
    }

    private static TransactionReceipt receipt(String status, long blockNumber) {
        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus(status);
        receipt.setBlockNumber(Numeric.encodeQuantity(BigInteger.valueOf(blockNumber)));
        return receipt;
    }
}