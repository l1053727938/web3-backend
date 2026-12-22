package com.ray.web3.service.impl;

import com.ray.web3.config.DepositProperties;
import com.ray.web3.config.InfuraProperties;
import com.ray.web3.config.SweepProperties;
import com.ray.web3.mapper.DepositWalletMapper;
import com.ray.web3.mapper.SweepBatchMapper;
import com.ray.web3.mapper.SweepItemMapper;
import com.ray.web3.model.entity.DepositWallet;
import com.ray.web3.model.entity.SweepBatch;
import com.ray.web3.model.entity.SweepItem;
import com.ray.web3.model.vo.BalanceVO;
import com.ray.web3.model.vo.SweepRunResult;
import com.ray.web3.service.ChainService;
import com.ray.web3.service.GasEstimateService;
import com.ray.web3.service.SweepNonceService;
import com.ray.web3.service.TokenBalanceService;
import com.ray.web3.service.TokenMetadataService;
import com.ray.web3.util.TransactionSendLimiter;
import com.ray.web3.util.TransactionSigner;
import com.ray.web3.wallet.HdAddressDeriver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.web3j.crypto.Credentials;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.Response;
import org.web3j.protocol.core.methods.response.EthSendTransaction;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 归集服务单测（第 6 周 Day 5-6）
 * <p>
 * 锁死：dust 三条件、逐笔 ERC-20 transfer、独立 nonce、来源 ETH gas 检查、
 * 网络不确定保留 INIT、节点拒绝 FAILED + 回拨。
 */
@ExtendWith(MockitoExtension.class)
class SweepServiceImplTest {

    private static final String SOURCE_PK =
            "0x59c6995e998f97a5a0044966f0945389dc9e86dae88c7a8412f4603b6b78690d";
    private static final String SOURCE_ADDR = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8";
    private static final String TO_ADDR = "0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266";
    private static final String CONTRACT = "0x1111111111111111111111111111111111111111";
    private static final long CHAIN_ID = 31337L;
    private static final BigInteger GWEI = BigInteger.valueOf(1_000_000_000L);
    private static final BigInteger BALANCE = new BigInteger("100000000000000000000"); // 100 token, 18 decimals

    @Mock
    private DepositWalletMapper depositWalletMapper;
    @Mock
    private HdAddressDeriver hdAddressDeriver;
    @Mock
    private TokenBalanceService tokenBalanceService;
    @Mock
    private TokenMetadataService tokenMetadataService;
    @Mock
    private ObjectProvider<GasEstimateService> gasProvider;
    @Mock
    private GasEstimateService gasEstimateService;
    @Mock
    private ChainService chainService;
    @Mock
    private SweepNonceService sweepNonceService;
    @Mock
    private SweepBatchMapper sweepBatchMapper;
    @Mock
    private SweepItemMapper sweepItemMapper;
    @Mock
    private Web3j web3j;
    @Mock
    private TransactionSendLimiter sendLimiter;

    private SweepProperties sweepProperties;
    private DepositProperties depositProperties;
    private SweepServiceImpl service;
    private Credentials sourceCredentials;

    @BeforeEach
    void setUp() {
        sweepProperties = new SweepProperties();
        sweepProperties.setEnabled(true);
        sweepProperties.setToAddress(TO_ADDR);
        sweepProperties.setMinAmount(new BigDecimal("10"));
        sweepProperties.setMaxCurrenciesPerAddress(3);
        sweepProperties.setMaxAddressesPerRun(100);
        sweepProperties.setTrackBatchSize(100);

        depositProperties = new DepositProperties();
        depositProperties.getTokenSymbols().put(CONTRACT, "SWT");

        InfuraProperties infuraProperties = new InfuraProperties();
        infuraProperties.setChainId(CHAIN_ID);
        sourceCredentials = TransactionSigner.credentialsOf(SOURCE_PK);

        service = new SweepServiceImpl(sweepProperties, depositProperties,
                depositWalletMapper, hdAddressDeriver, tokenBalanceService,
                tokenMetadataService, gasProvider, chainService, sweepNonceService,
                sweepBatchMapper, sweepItemMapper, web3j, infuraProperties, sendLimiter);
    }

    @Test
    void 未启用时返回DISABLED() {
        sweepProperties.setEnabled(false);

        SweepRunResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("DISABLED");
        verifyNoInteractions(depositWalletMapper, sweepItemMapper, web3j);
    }

    @Test
    void 未配置归集目标时返回CONFIG_ERROR() {
        sweepProperties.setToAddress("");

        assertThat(service.runOnce().outcome()).isEqualTo("CONFIG_ERROR");
        verifyNoInteractions(depositWalletMapper, sweepItemMapper);
    }

    @Test
    void 没有可扫描地址时返回NO_CANDIDATES() {
        when(gasProvider.getIfAvailable()).thenReturn(gasEstimateService);
        when(depositWalletMapper.selectUserWalletsForSweep(CHAIN_ID, 100)).thenReturn(List.of());

        assertThat(service.runOnce().outcome()).isEqualTo("NO_CANDIDATES");
        verifyNoInteractions(tokenBalanceService);
        verify(sweepItemMapper, never()).insert(any(SweepItem.class));
    }

    @Test
    void 单地址币种数达到上限应跳过() {
        when(gasProvider.getIfAvailable()).thenReturn(gasEstimateService);
        stubWallet();
        for (int i = 1; i <= 3; i++) {
            String extra = "0x" + "2".repeat(40 - String.valueOf(i).length()) + i;
            depositProperties.getTokenSymbols().put(extra, "T" + i);
            when(tokenBalanceService.balanceOf(extra, SOURCE_ADDR)).thenReturn(BALANCE);
            when(tokenMetadataService.decimals(extra)).thenReturn(18);
        }
        when(tokenBalanceService.balanceOf(CONTRACT, SOURCE_ADDR)).thenReturn(BALANCE);
        when(tokenMetadataService.decimals(CONTRACT)).thenReturn(18);

        SweepRunResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("NO_CANDIDATES");
        verify(sweepItemMapper, never()).insert(any(SweepItem.class));
        verify(sweepNonceService, never()).allocateNext(anyLong(), anyString());
    }

    @Test
    void 成功归集应建批次并逐笔广播() throws Exception {
        stubHappyPath();
        stubSend(success("0xsweephash"));
        when(sweepItemMapper.selectByBatchNo(anyString()))
                .thenReturn(List.of(item("SUCCESS")));

        SweepRunResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("SENT");
        assertThat(result.batchNos()).hasSize(1);
        assertThat(result.itemCount()).isEqualTo(1);

        ArgumentCaptor<SweepBatch> batchCaptor = ArgumentCaptor.forClass(SweepBatch.class);
        verify(sweepBatchMapper).insert(batchCaptor.capture());
        SweepBatch batch = batchCaptor.getValue();
        assertThat(batch.getCurrency()).isEqualTo("SWT");
        assertThat(batch.getContractAddress()).isEqualTo(CONTRACT);
        assertThat(batch.getToAddress()).isEqualTo(TO_ADDR);
        assertThat(batch.getItemCount()).isEqualTo(1);
        assertThat(new BigInteger(batch.getTotalRawAmount())).isEqualTo(BALANCE);

        ArgumentCaptor<SweepItem> itemCaptor = ArgumentCaptor.forClass(SweepItem.class);
        verify(sweepItemMapper).insert(itemCaptor.capture());
        SweepItem inserted = itemCaptor.getValue();
        assertThat(inserted.getFromAddress()).isEqualTo(SOURCE_ADDR);
        assertThat(inserted.getRawAmount()).isEqualTo(BALANCE.toString());
        assertThat(inserted.getNonce()).isEqualTo(BigInteger.valueOf(7));
        assertThat(inserted.getRawTx()).startsWith("0x");
        assertThat(inserted.getStatus()).isEqualTo("INIT");

        verify(sendLimiter).acquire();
        verify(sweepItemMapper).markBroadcast(1L, "0xsweephash");
        verify(sweepBatchMapper).updateStatus(eq(batch.getBatchNo()), eq("SUCCESS"), isNull());
    }

    @Test
    void 节点拒绝应FAILED并回拨来源nonce() throws Exception {
        stubHappyPath();
        stubSend(error("insufficient funds for gas * price + value"));
        when(sweepItemMapper.selectByBatchNo(anyString()))
                .thenReturn(List.of(item("FAILED")));

        SweepRunResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("SENT");
        verify(sweepItemMapper).markFailed(eq(1L), contains("insufficient funds"));
        verify(sweepNonceService).reallocateAfterReject(CHAIN_ID, SOURCE_ADDR);
        verify(sweepItemMapper, never()).markBroadcast(any(), anyString());
        verify(sweepBatchMapper).updateStatus(anyString(), eq("FAILED"), anyString());
    }

    @Test
    void 网络不确定应保留INIT和rawTx() throws Exception {
        stubHappyPath();
        stubSendThrow(new IOException("timeout"));
        when(sweepItemMapper.selectByBatchNo(anyString()))
                .thenReturn(List.of(item("INIT")));

        SweepRunResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("SENT");
        ArgumentCaptor<SweepItem> captor = ArgumentCaptor.forClass(SweepItem.class);
        verify(sweepItemMapper).insert(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("INIT");
        assertThat(captor.getValue().getRawTx()).startsWith("0x");
        verify(sweepItemMapper, never()).markBroadcast(any(), anyString());
        verify(sweepItemMapper, never()).markFailed(any(), anyString());
    }

    @Test
    void 来源地址ETH不足支付gas应直接FAILED() {
        stubWallet();
        when(gasProvider.getIfAvailable()).thenReturn(gasEstimateService);
        when(tokenBalanceService.balanceOf(CONTRACT, SOURCE_ADDR)).thenReturn(BALANCE);
        when(tokenMetadataService.decimals(CONTRACT)).thenReturn(18);
        when(gasEstimateService.currentGasPrice()).thenReturn(BigInteger.valueOf(20).multiply(GWEI));
        when(gasEstimateService.estimateGasLimit(eq(SOURCE_ADDR), eq(CONTRACT), anyString()))
                .thenReturn(BigInteger.valueOf(60_000));
        when(chainService.getBalance(SOURCE_ADDR))
                .thenReturn(new BalanceVO(SOURCE_ADDR, BigInteger.ONE, BigDecimal.ZERO));
        when(sweepItemMapper.selectByBatchNo(anyString()))
                .thenReturn(List.of(item("FAILED")));

        service.runOnce();

        ArgumentCaptor<SweepItem> captor = ArgumentCaptor.forClass(SweepItem.class);
        verify(sweepItemMapper).insert(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("FAILED");
        assertThat(captor.getValue().getErrorMessage()).contains("ETH 不足");
        verify(sweepNonceService, never()).allocateNext(anyLong(), anyString());
        verifyNoInteractions(web3j);
    }

    // ------------------------------------------------------------------

    private void stubWallet() {
        DepositWallet wallet = new DepositWallet();
        wallet.setChainId(CHAIN_ID);
        wallet.setAddress(SOURCE_ADDR);
        wallet.setWalletType("USER");
        wallet.setUserId("1");
        wallet.setDerivationIndex(1001);
        wallet.setStatus(1);
        when(depositWalletMapper.selectUserWalletsForSweep(CHAIN_ID, 100)).thenReturn(List.of(wallet));
        when(hdAddressDeriver.credentialsByIndex(1001)).thenReturn(sourceCredentials);
    }

    private void stubHappyPath() throws Exception {
        stubWallet();
        when(tokenBalanceService.balanceOf(CONTRACT, SOURCE_ADDR)).thenReturn(BALANCE);
        when(tokenMetadataService.decimals(CONTRACT)).thenReturn(18);
        when(tokenMetadataService.symbol(CONTRACT)).thenReturn("SWT");
        when(gasProvider.getIfAvailable()).thenReturn(gasEstimateService);
        when(gasEstimateService.currentGasPrice()).thenReturn(BigInteger.valueOf(20).multiply(GWEI));
        when(gasEstimateService.estimateGasLimit(eq(SOURCE_ADDR), eq(CONTRACT), anyString()))
                .thenReturn(BigInteger.valueOf(60_000));
        when(chainService.getBalance(SOURCE_ADDR))
                .thenReturn(new BalanceVO(SOURCE_ADDR, new BigInteger("1000000000000000000"), BigDecimal.ONE));
        when(sweepNonceService.allocateNext(CHAIN_ID, SOURCE_ADDR)).thenReturn(BigInteger.valueOf(7));
        when(sweepItemMapper.insert(any(SweepItem.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, SweepItem.class).setId(1L);
            return 1;
        });
        when(sweepBatchMapper.insert(any(SweepBatch.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, SweepBatch.class).setId(1L);
            return 1;
        });
    }

    private void stubSend(EthSendTransaction response) throws Exception {
        @SuppressWarnings("unchecked")
        Request<?, EthSendTransaction> request = mock(Request.class);
        doReturn(request).when(web3j).ethSendRawTransaction(anyString());
        doReturn(response).when(request).send();
    }

    private void stubSendThrow(Exception exception) throws Exception {
        @SuppressWarnings("unchecked")
        Request<?, EthSendTransaction> request = mock(Request.class);
        doReturn(request).when(web3j).ethSendRawTransaction(anyString());
        doThrow(exception).when(request).send();
    }

    private static EthSendTransaction success(String hash) {
        EthSendTransaction response = new EthSendTransaction();
        response.setResult(hash);
        return response;
    }

    private static EthSendTransaction error(String message) {
        EthSendTransaction response = new EthSendTransaction();
        response.setError(new Response.Error(3, message));
        return response;
    }

    private static SweepItem item(String status) {
        SweepItem item = new SweepItem();
        item.setId(1L);
        item.setBatchNo("SW1");
        item.setStatus(status);
        return item;
    }
}