package com.ray.web3.service.impl;

import com.ray.web3.mapper.GasRefillNonceMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.methods.response.EthGetTransactionCount;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 补充账户独立 Nonce 服务单测（第 6 周 Day 3-4）
 */
@ExtendWith(MockitoExtension.class)
class GasRefillNonceServiceImplTest {

    private static final long CHAIN_ID = 31337L;
    private static final String ADDRESS = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8";

    @Mock
    private GasRefillNonceMapper nonceMapper;
    @Mock
    private Web3j web3j;

    private GasRefillNonceServiceImpl service;

    @BeforeEach
    void setUp() {
        TransactionTemplate transactionTemplate =
                new TransactionTemplate(mock(PlatformTransactionManager.class));
        service = new GasRefillNonceServiceImpl(nonceMapper, web3j, transactionTemplate);
    }

    @Test
    void 分配Nonce应在行锁事务内加一() {
        when(nonceMapper.selectCurrent(CHAIN_ID, ADDRESS)).thenReturn(BigInteger.valueOf(5));
        when(nonceMapper.selectForUpdate(CHAIN_ID, ADDRESS)).thenReturn(BigInteger.valueOf(5));
        when(nonceMapper.updateNext(CHAIN_ID, ADDRESS, BigInteger.valueOf(6))).thenReturn(1);

        BigInteger allocated = service.allocateNext(CHAIN_ID, ADDRESS);

        assertThat(allocated).isEqualTo(BigInteger.valueOf(5));
        verify(nonceMapper).selectForUpdate(CHAIN_ID, ADDRESS);
        verify(nonceMapper).updateNext(CHAIN_ID, ADDRESS, BigInteger.valueOf(6));
    }

    @Test
    void 首次分配应以链上pending为种子() throws Exception {
        when(nonceMapper.selectCurrent(CHAIN_ID, ADDRESS)).thenReturn(null);
        @SuppressWarnings("unchecked")
        Request<?, EthGetTransactionCount> request = mock(Request.class);
        EthGetTransactionCount response = new EthGetTransactionCount();
        response.setResult("0x3");
        doReturn(request).when(web3j).ethGetTransactionCount(eq(ADDRESS), any());
        doReturn(response).when(request).send();
        when(nonceMapper.insertIgnore(CHAIN_ID, ADDRESS, BigInteger.valueOf(3))).thenReturn(1);
        when(nonceMapper.selectForUpdate(CHAIN_ID, ADDRESS)).thenReturn(BigInteger.valueOf(3));
        when(nonceMapper.updateNext(CHAIN_ID, ADDRESS, BigInteger.valueOf(4))).thenReturn(1);

        assertThat(service.allocateNext(CHAIN_ID, ADDRESS)).isEqualTo(BigInteger.valueOf(3));

        verify(nonceMapper).insertIgnore(CHAIN_ID, ADDRESS, BigInteger.valueOf(3));
        verify(nonceMapper).updateNext(CHAIN_ID, ADDRESS, BigInteger.valueOf(4));
    }

    @Test
    void 显式拒绝应回拨到链上pending() throws Exception {
        @SuppressWarnings("unchecked")
        Request<?, EthGetTransactionCount> request = mock(Request.class);
        EthGetTransactionCount response = new EthGetTransactionCount();
        response.setResult("0x4");
        doReturn(request).when(web3j).ethGetTransactionCount(eq(ADDRESS), any());
        doReturn(response).when(request).send();
        when(nonceMapper.selectForUpdate(CHAIN_ID, ADDRESS)).thenReturn(BigInteger.valueOf(6));
        when(nonceMapper.updateNext(CHAIN_ID, ADDRESS, BigInteger.valueOf(4))).thenReturn(1);

        service.reallocateAfterReject(CHAIN_ID, ADDRESS);

        verify(nonceMapper).updateNext(CHAIN_ID, ADDRESS, BigInteger.valueOf(4));
    }
}