package com.ray.web3.service.impl;

import com.ray.web3.config.DepositConsumerProperties;
import com.ray.web3.config.DepositProperties;
import com.ray.web3.config.WithdrawProperties;
import com.ray.web3.exception.LedgerPostingException;
import com.ray.web3.ledger.mapper.AccountMapper;
import com.ray.web3.model.entity.Account;
import com.ray.web3.model.entity.WithdrawRecord;
import com.ray.web3.service.Erc20WithdrawService;
import com.ray.web3.service.LedgerAccountService;
import com.ray.web3.service.LedgerService;
import com.ray.web3.service.TokenMetadataService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 提币申请编排单测（第 5 周：提币冻结链路；第 7 周 Day 1-2：三件事分离 + 手续费分录）
 * <p>
 * 锁死顺序与失败语义：先落 INIT → 再冻结净额 → 再扣手续费（FEE 分录）→ 最后广播；
 * 冻结失败必须放弃记录且绝不广播；手续费扣减失败必须解冻净额并放弃记录，也不能广播。
 */
@ExtendWith(MockitoExtension.class)
class WithdrawApplyServiceTest {

    private static final String CONTRACT = "0x5fbdb2315678afecb367f032d93f642f64180aa3";
    private static final String RECIPIENT = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8";
    private static final String CURRENCY = "USDT";
    private static final long USER_ID = 10001L;
    private static final long ACCOUNT_ID = 900001L;
    private static final long PLATFORM_ACCOUNT_ID = 900101L;
    private static final long FEE_ACCOUNT_ID = 900102L;

    @Mock
    private Erc20WithdrawService withdrawService;
    @Mock
    private LedgerService ledgerService;
    @Mock
    private LedgerAccountService ledgerAccountService;
    @Mock
    private AccountMapper accountMapper;
    @Mock
    private TokenMetadataService tokenMetadataService;

    private WithdrawProperties withdrawProperties;
    private WithdrawApplyServiceImpl service;

    @BeforeEach
    void setUp() {
        DepositProperties depositProperties = new DepositProperties();
        depositProperties.getTokenSymbols().put(CONTRACT, CURRENCY);
        DepositConsumerProperties consumerProperties = new DepositConsumerProperties();
        consumerProperties.setUserAccountType("SPOT");
        consumerProperties.setPlatformLiabilityAccountId(PLATFORM_ACCOUNT_ID);
        withdrawProperties = new WithdrawProperties();
        withdrawProperties.setPlatformFeeAccountId(FEE_ACCOUNT_ID);
        service = new WithdrawApplyServiceImpl(withdrawService, ledgerService, ledgerAccountService,
                accountMapper, tokenMetadataService, depositProperties, consumerProperties, withdrawProperties);
    }

    @Test
    void 成功路径应先落INIT再冻结最后广播() {
        BigInteger raw = BigInteger.valueOf(1_000_000L);
        WithdrawRecord prepared = record();
        when(tokenMetadataService.decimals(CONTRACT)).thenReturn(6);
        when(accountMapper.selectById(PLATFORM_ACCOUNT_ID)).thenReturn(platformAccount());
        when(accountMapper.selectByUserTypeCurrency(USER_ID, "SPOT", CURRENCY)).thenReturn(account());
        when(withdrawService.prepareWithdraw(CONTRACT, RECIPIENT, raw, BigDecimal.ZERO)).thenReturn(prepared);
        WithdrawRecord broadcast = record();
        broadcast.setStatus("BROADCAST");
        when(withdrawService.broadcastPrepared(prepared)).thenReturn(broadcast);

        WithdrawRecord result = service.apply(USER_ID, CONTRACT, RECIPIENT, raw, CURRENCY);

        assertThat(result.getStatus()).isEqualTo("BROADCAST");
        ArgumentCaptor<BigDecimal> amount = ArgumentCaptor.forClass(BigDecimal.class);
        InOrder order = inOrder(withdrawService, ledgerService);
        order.verify(withdrawService).prepareWithdraw(CONTRACT, RECIPIENT, raw, BigDecimal.ZERO);
        order.verify(ledgerService).freeze(eq("WD1"), eq(ACCOUNT_ID), amount.capture(), eq(CURRENCY));
        order.verify(withdrawService).broadcastPrepared(prepared);
        assertThat(amount.getValue()).isEqualByComparingTo("1");
        verify(ledgerAccountService).ensureAccount(USER_ID, "SPOT", CURRENCY);
        verify(ledgerService, never()).chargeWithdrawFee(anyString(), anyLong(), anyLong(), any(), anyString());
        verify(withdrawService, never()).abortPrepared(any(), anyString());
    }

    @Test
    void 带手续费应冻结净额并扣手续费再广播() {
        // 用户提 100 USDT、手续费 1 USDT → 链上净额 99 USDT（6 位精度）
        BigInteger gross = new BigInteger("100000000");
        BigInteger feeRaw = new BigInteger("1000000");
        BigInteger net = new BigInteger("99000000");
        BigDecimal feeAmount = new BigDecimal("1.000000");
        BigDecimal netAmount = new BigDecimal("99.000000");
        WithdrawRecord prepared = record();
        prepared.setFee(feeAmount);
        WithdrawRecord broadcast = record();
        broadcast.setStatus("BROADCAST");

        when(tokenMetadataService.decimals(CONTRACT)).thenReturn(6);
        when(accountMapper.selectById(PLATFORM_ACCOUNT_ID)).thenReturn(platformAccount());
        when(accountMapper.selectById(FEE_ACCOUNT_ID)).thenReturn(feeAccount());
        when(accountMapper.selectByUserTypeCurrency(USER_ID, "SPOT", CURRENCY)).thenReturn(account());
        when(withdrawService.prepareWithdraw(eq(CONTRACT), eq(RECIPIENT), eq(net),
                argThat(f -> f != null && f.compareTo(feeAmount) == 0))).thenReturn(prepared);
        when(withdrawService.broadcastPrepared(prepared)).thenReturn(broadcast);

        WithdrawRecord result = service.apply(USER_ID, CONTRACT, RECIPIENT, gross, feeRaw, CURRENCY);

        assertThat(result.getStatus()).isEqualTo("BROADCAST");
        InOrder order = inOrder(withdrawService, ledgerService);
        order.verify(withdrawService).prepareWithdraw(eq(CONTRACT), eq(RECIPIENT), eq(net),
                argThat(f -> f != null && f.compareTo(feeAmount) == 0));
        order.verify(ledgerService).freeze(eq("WD1"), eq(ACCOUNT_ID),
                argThat(a -> a != null && a.compareTo(netAmount) == 0), eq(CURRENCY));
        order.verify(ledgerService).chargeWithdrawFee(eq("WD1"), eq(ACCOUNT_ID), eq(FEE_ACCOUNT_ID),
                argThat(f -> f != null && f.compareTo(feeAmount) == 0), eq(CURRENCY));
        order.verify(withdrawService).broadcastPrepared(prepared);
        verify(withdrawService, never()).abortPrepared(any(), anyString());
    }

    @Test
    void 手续费扣减失败应解冻净额并放弃记录不广播() {
        BigInteger gross = new BigInteger("100000000");
        BigInteger feeRaw = new BigInteger("1000000");
        WithdrawRecord prepared = record();
        when(tokenMetadataService.decimals(CONTRACT)).thenReturn(6);
        when(accountMapper.selectById(PLATFORM_ACCOUNT_ID)).thenReturn(platformAccount());
        when(accountMapper.selectById(FEE_ACCOUNT_ID)).thenReturn(feeAccount());
        when(accountMapper.selectByUserTypeCurrency(USER_ID, "SPOT", CURRENCY)).thenReturn(account());
        when(withdrawService.prepareWithdraw(eq(CONTRACT), eq(RECIPIENT), any(), any())).thenReturn(prepared);
        doThrow(new LedgerPostingException("子账余额不足"))
                .when(ledgerService).chargeWithdrawFee(eq("WD1"), eq(ACCOUNT_ID), eq(FEE_ACCOUNT_ID),
                        any(), eq(CURRENCY));

        assertThatThrownBy(() -> service.apply(USER_ID, CONTRACT, RECIPIENT, gross, feeRaw, CURRENCY))
                .isInstanceOf(LedgerPostingException.class)
                .hasMessageContaining("子账余额不足");

        InOrder order = inOrder(withdrawService, ledgerService);
        order.verify(ledgerService).freeze(eq("WD1"), eq(ACCOUNT_ID), any(), eq(CURRENCY));
        order.verify(ledgerService).chargeWithdrawFee(eq("WD1"), eq(ACCOUNT_ID), eq(FEE_ACCOUNT_ID),
                any(), eq(CURRENCY));
        order.verify(ledgerService).refundWithdrawFreeze("WD1");
        order.verify(withdrawService).abortPrepared(eq(prepared), contains("账本手续费扣减失败"));
        verify(withdrawService, never()).broadcastPrepared(any());
    }

    @Test
    void 冻结失败应放弃记录且不广播() {
        BigInteger raw = BigInteger.valueOf(1_000_000L);
        WithdrawRecord prepared = record();
        when(tokenMetadataService.decimals(CONTRACT)).thenReturn(6);
        when(accountMapper.selectById(PLATFORM_ACCOUNT_ID)).thenReturn(platformAccount());
        when(accountMapper.selectByUserTypeCurrency(USER_ID, "SPOT", CURRENCY)).thenReturn(account());
        when(withdrawService.prepareWithdraw(CONTRACT, RECIPIENT, raw, BigDecimal.ZERO)).thenReturn(prepared);
        doThrow(new IllegalStateException("子账余额不足"))
                .when(ledgerService).freeze(eq("WD1"), eq(ACCOUNT_ID), any(), eq(CURRENCY));

        assertThatThrownBy(() -> service.apply(USER_ID, CONTRACT, RECIPIENT, raw, CURRENCY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("提币冻结失败");

        verify(withdrawService).abortPrepared(eq(prepared), contains("账本冻结失败"));
        verify(withdrawService, never()).broadcastPrepared(any());
    }

    @Test
    void 准备阶段失败不应触发冻结() {
        BigInteger raw = BigInteger.valueOf(1_000_000L);
        when(tokenMetadataService.decimals(CONTRACT)).thenReturn(6);
        when(accountMapper.selectById(PLATFORM_ACCOUNT_ID)).thenReturn(platformAccount());
        when(accountMapper.selectByUserTypeCurrency(USER_ID, "SPOT", CURRENCY)).thenReturn(account());
        when(withdrawService.prepareWithdraw(CONTRACT, RECIPIENT, raw, BigDecimal.ZERO))
                .thenThrow(new IllegalStateException("gas 估算失败"));

        assertThatThrownBy(() -> service.apply(USER_ID, CONTRACT, RECIPIENT, raw, CURRENCY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("gas 估算失败");

        verifyNoInteractions(ledgerService);
    }

    @Test
    void 币种与合约配置不一致应拒绝() {
        assertThatThrownBy(() -> service.apply(USER_ID, CONTRACT, RECIPIENT,
                BigInteger.ONE, "ETH"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("币种与合约不匹配");
        verifyNoInteractions(withdrawService, ledgerService, ledgerAccountService);
    }

    @Test
    void 手续费不得大于等于申请总额() {
        assertThatThrownBy(() -> service.apply(USER_ID, CONTRACT, RECIPIENT,
                BigInteger.valueOf(100), BigInteger.valueOf(100), CURRENCY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("手续费必须小于申请总额");
        verifyNoInteractions(withdrawService, ledgerService, ledgerAccountService);
    }

    @Test
    void 负手续费应拒绝() {
        assertThatThrownBy(() -> service.apply(USER_ID, CONTRACT, RECIPIENT,
                BigInteger.valueOf(100), BigInteger.ONE.negate(), CURRENCY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("手续费不能为负数");
        verifyNoInteractions(withdrawService, ledgerService, ledgerAccountService);
    }

    @Test
    void 手续费账户不可用应拒绝且不准备交易() {
        when(accountMapper.selectById(PLATFORM_ACCOUNT_ID)).thenReturn(platformAccount());
        Account wrong = account();
        wrong.setId(FEE_ACCOUNT_ID);
        wrong.setCurrency(CURRENCY);
        wrong.setAccountType("SPOT");
        when(accountMapper.selectById(FEE_ACCOUNT_ID)).thenReturn(wrong);

        assertThatThrownBy(() -> service.apply(USER_ID, CONTRACT, RECIPIENT,
                BigInteger.valueOf(100), BigInteger.ONE, CURRENCY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("平台手续费账户不可用");
        verify(withdrawService, never()).prepareWithdraw(anyString(), anyString(), any(), any());
        verifyNoInteractions(ledgerService, ledgerAccountService);
    }

    @Test
    void 用户账户不存在应拒绝且不准备交易() {
        when(tokenMetadataService.decimals(CONTRACT)).thenReturn(6);
        when(accountMapper.selectById(PLATFORM_ACCOUNT_ID)).thenReturn(platformAccount());
        when(accountMapper.selectByUserTypeCurrency(USER_ID, "SPOT", CURRENCY)).thenReturn(null);

        assertThatThrownBy(() -> service.apply(USER_ID, CONTRACT, RECIPIENT,
                BigInteger.ONE, CURRENCY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("用户账户不存在");
        verify(withdrawService, never()).prepareWithdraw(anyString(), anyString(), any(), any());
        verifyNoInteractions(ledgerService);
    }

    private static WithdrawRecord record() {
        WithdrawRecord record = new WithdrawRecord();
        record.setWithdrawNo("WD1");
        record.setChainId(31337L);
        record.setFromAddress("0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266");
        record.setStatus("INIT");
        return record;
    }

    private static Account account() {
        Account account = new Account();
        account.setId(ACCOUNT_ID);
        return account;
    }

    private static Account platformAccount() {
        Account account = new Account();
        account.setId(PLATFORM_ACCOUNT_ID);
        account.setAccountType("PLATFORM");
        account.setCurrency(CURRENCY);
        return account;
    }

    private static Account feeAccount() {
        Account account = new Account();
        account.setId(FEE_ACCOUNT_ID);
        account.setAccountType("PLATFORM");
        account.setCurrency(CURRENCY);
        return account;
    }
}
