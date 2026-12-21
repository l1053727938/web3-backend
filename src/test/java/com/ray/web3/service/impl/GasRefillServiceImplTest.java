package com.ray.web3.service.impl;

import com.ray.web3.config.GasProperties;
import com.ray.web3.config.InfuraProperties;
import com.ray.web3.mapper.GasRefillTxMapper;
import com.ray.web3.model.entity.GasRefillTx;
import com.ray.web3.model.vo.BalanceVO;
import com.ray.web3.model.vo.GasRefillResult;
import com.ray.web3.model.vo.GasWaterLevelVO;
import com.ray.web3.service.ChainService;
import com.ray.web3.service.GasInsightService;
import com.ray.web3.service.GasRefillNonceService;
import com.ray.web3.util.TransactionSendLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.web3j.crypto.Hash;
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
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Gas 水位补充服务单测（第 6 周 Day 3-4）
 * <p>
 * 锁死：独立 nonce、在途不重复补充、归集余额校验、网络不确定保留 INIT + raw_tx、
 * 节点拒绝才 FAILED + 回拨。
 */
@ExtendWith(MockitoExtension.class)
class GasRefillServiceImplTest {

    /** Anvil #1：本地作为归集/补充账户 */
    private static final String SOURCE_PK =
            "0x59c6995e998f97a5a0044966f0945389dc9e86dae88c7a8412f4603b6b78690d";
    private static final String SOURCE_ADDR = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8";
    /** Anvil #0：热钱包 */
    private static final String HOT_ADDR = "0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266";
    private static final long CHAIN_ID = 31337L;
    private static final BigInteger GWEI = BigInteger.valueOf(1_000_000_000L);

    @Mock
    private ObjectProvider<GasInsightService> gasInsightProvider;
    @Mock
    private GasInsightService gasInsightService;
    @Mock
    private ChainService chainService;
    @Mock
    private GasRefillTxMapper refillTxMapper;
    @Mock
    private GasRefillNonceService refillNonceService;
    @Mock
    private Web3j web3j;
    @Mock
    private TransactionSendLimiter sendLimiter;

    private GasProperties gasProperties;
    private GasRefillServiceImpl service;

    @BeforeEach
    void setUp() {
        gasProperties = new GasProperties();
        GasProperties.Refill refill = gasProperties.getRefill();
        refill.setEnabled(true);
        refill.setFromPrivateKey(SOURCE_PK);
        refill.setMinTopUpWei(BigInteger.ZERO);
        refill.setMaxTopUpWei(new BigInteger("1000000000000000000"));
        refill.setGasLimit(21_000L);
        refill.setTrackBatchSize(100);

        InfuraProperties infuraProperties = new InfuraProperties();
        infuraProperties.setChainId(CHAIN_ID);
        service = new GasRefillServiceImpl(gasProperties, gasInsightProvider, chainService,
                refillTxMapper, refillNonceService, web3j, infuraProperties, sendLimiter);
    }

    @Test
    void 未启用时直接返回DISABLED() {
        gasProperties.getRefill().setEnabled(false);

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("DISABLED");
        verifyNoInteractions(refillTxMapper, refillNonceService, chainService, web3j, gasInsightProvider);
    }

    @Test
    void 未配置归集私钥时返回CONFIG_ERROR() {
        gasProperties.getRefill().setFromPrivateKey("");

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("CONFIG_ERROR");
        verifyNoInteractions(refillTxMapper, refillNonceService, chainService, web3j, gasInsightProvider);
    }

    @Test
    void 已在途时跳过不重复补充() {
        when(refillTxMapper.countInFlight()).thenReturn(1);

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("IN_FLIGHT");
        verifyNoInteractions(refillNonceService);
        verify(refillTxMapper, never()).insert(any(GasRefillTx.class));
    }

    @Test
    void 水位充足时跳过() {
        stubWaterLevel(level(HOT_ADDR, false, "0"));
        when(refillTxMapper.countInFlight()).thenReturn(0);

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("NO_DEFICIT");
        verifyNoInteractions(refillNonceService, web3j);
    }

    @Test
    void 归集账户余额不足以覆盖gas时跳过() {
        stubWaterLevel(level(HOT_ADDR, true, "10000000000000000"));
        when(refillTxMapper.countInFlight()).thenReturn(0);
        when(chainService.getBalance(SOURCE_ADDR))
                .thenReturn(new BalanceVO(SOURCE_ADDR, BigInteger.valueOf(100_000_000_000L), BigDecimal.ZERO));

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("SOURCE_INSUFFICIENT");
        verifyNoInteractions(refillNonceService, web3j);
    }

    @Test
    void 归集账户与热钱包相同应拒绝() {
        stubWaterLevel(level(SOURCE_ADDR, true, "10000000000000000"));
        when(refillTxMapper.countInFlight()).thenReturn(0);

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("CONFIG_ERROR");
        assertThat(result.message()).contains("同一地址");
        verifyNoInteractions(refillNonceService, web3j);
    }

    @Test
    void 成功补充应落INIT并广播() throws Exception {
        BigInteger deficit = new BigInteger("10000000000000000"); // 0.01 ETH
        stubWaterLevel(level(HOT_ADDR, true, deficit.toString()));
        when(refillTxMapper.countInFlight()).thenReturn(0);
        when(chainService.getBalance(SOURCE_ADDR))
                .thenReturn(new BalanceVO(SOURCE_ADDR, new BigInteger("1000000000000000000"), new BigDecimal("1")));
        when(refillNonceService.allocateNext(CHAIN_ID, SOURCE_ADDR)).thenReturn(BigInteger.valueOf(7));
        stubSend(success("0xrefillhash"));

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("BROADCAST");
        assertThat(result.txHash()).isEqualTo("0xrefillhash");

        ArgumentCaptor<GasRefillTx> captor = ArgumentCaptor.forClass(GasRefillTx.class);
        verify(refillTxMapper).insert(captor.capture());
        GasRefillTx inserted = captor.getValue();
        assertThat(inserted.getStatus()).isEqualTo("INIT");
        assertThat(inserted.getFromAddress()).isEqualTo(SOURCE_ADDR);
        assertThat(inserted.getToAddress()).isEqualTo(HOT_ADDR);
        assertThat(inserted.getNonce()).isEqualTo(BigInteger.valueOf(7));
        assertThat(inserted.getAmountWei()).isEqualTo(deficit.toString());
        assertThat(inserted.getRawTx()).startsWith("0x");

        verify(sendLimiter).acquire();
        verify(refillTxMapper).markBroadcast(eq(inserted.getRefillNo()), eq("0xrefillhash"));
    }

    @Test
    void 节点拒绝应FAILED并回拨独立nonce() throws Exception {
        stubWaterLevel(level(HOT_ADDR, true, "10000000000000000"));
        when(refillTxMapper.countInFlight()).thenReturn(0);
        when(chainService.getBalance(SOURCE_ADDR))
                .thenReturn(new BalanceVO(SOURCE_ADDR, new BigInteger("1000000000000000000"), new BigDecimal("1")));
        when(refillNonceService.allocateNext(CHAIN_ID, SOURCE_ADDR)).thenReturn(BigInteger.valueOf(7));
        stubSend(error("insufficient funds for gas * price + value"));

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("FAILED");
        verify(refillTxMapper).markFailed(anyString(), contains("insufficient funds"));
        verify(refillNonceService).reallocateAfterReject(CHAIN_ID, SOURCE_ADDR);
        verify(refillTxMapper, never()).markBroadcast(anyString(), anyString());
    }

    @Test
    void 网络不确定应保留INIT等待原样重发() throws Exception {
        stubWaterLevel(level(HOT_ADDR, true, "10000000000000000"));
        when(refillTxMapper.countInFlight()).thenReturn(0);
        when(chainService.getBalance(SOURCE_ADDR))
                .thenReturn(new BalanceVO(SOURCE_ADDR, new BigInteger("1000000000000000000"), new BigDecimal("1")));
        when(refillNonceService.allocateNext(CHAIN_ID, SOURCE_ADDR)).thenReturn(BigInteger.valueOf(7));
        stubSendThrow(new IOException("timeout"));

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("INIT_PENDING");
        verify(refillTxMapper).insert(any(GasRefillTx.class));
        verify(refillTxMapper, never()).markFailed(anyString(), anyString());
        verify(refillTxMapper, never()).markBroadcast(anyString(), anyString());
        verify(refillNonceService, never()).reallocateAfterReject(anyLong(), anyString());
    }

    @Test
    void INIT重试命中alreadyKnown应按已广播接管() throws Exception {
        GasRefillTx init = new GasRefillTx();
        init.setRefillNo("GR-INIT");
        init.setRawTx("0xrawtx");
        when(refillTxMapper.selectInitWithRawTx(100)).thenReturn(List.of(init));
        stubSend(error("already known"));
        when(refillTxMapper.countInFlight()).thenReturn(1); // 重试后仍有在途，本轮到此为止

        GasRefillResult result = service.runOnce();

        assertThat(result.outcome()).isEqualTo("IN_FLIGHT");
        verify(refillTxMapper).markBroadcast("GR-INIT", Hash.sha3("0xrawtx"));
    }

    // ------------------------------------------------------------------

    private void stubWaterLevel(GasWaterLevelVO level) {
        when(gasInsightProvider.getIfAvailable()).thenReturn(gasInsightService);
        when(gasInsightService.waterLevel()).thenReturn(level);
    }

    private static GasWaterLevelVO level(String address, boolean needsTopUp, String deficitWei) {
        return new GasWaterLevelVO(address, BigInteger.ZERO,
                BigInteger.valueOf(20).multiply(GWEI), BigInteger.valueOf(60_000), 50,
                new BigInteger(deficitWei), new BigInteger(deficitWei), needsTopUp);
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

    private static EthSendTransaction success(String txHash) {
        EthSendTransaction response = new EthSendTransaction();
        response.setResult(txHash);
        return response;
    }

    private static EthSendTransaction error(String message) {
        EthSendTransaction response = new EthSendTransaction();
        response.setError(new Response.Error(3, message));
        return response;
    }
}