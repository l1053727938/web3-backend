package com.ray.web3.service.impl;

import com.ray.web3.exception.LedgerPostingException;
import com.ray.web3.exception.UnbalancedLedgerException;
import com.ray.web3.ledger.mapper.AccountMapper;
import com.ray.web3.ledger.mapper.LedgerEntryMapper;
import com.ray.web3.ledger.mapper.LedgerPostingMapper;
import com.ray.web3.consts.LedgerConsts;
import com.ray.web3.model.entity.Account;
import com.ray.web3.model.entity.LedgerEntry;
import com.ray.web3.model.entity.LedgerPosting;
import com.ray.web3.enums.BalanceType;
import com.ray.web3.enums.Direction;
import com.ray.web3.model.ledger.LedgerGroup;
import com.ray.web3.model.ledger.Posting;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 账本 {@code post()} 离线单测（第 2 周 Day 3-4）：全部 Mock，不连 MySQL
 * <p>
 * 重点验证两件事：
 * <ul>
 *   <li>借贷不平<b>不落库</b>——一条 SQL 都不该发出去；</li>
 *   <li>幂等命中 {@code uk_biz} 时<b>不再动余额</b>——重复投递不能二次扣款。</li>
 * </ul>
 * 另外覆盖加锁顺序（account_id 升序）与余额不足拦截。
 */
@ExtendWith(MockitoExtension.class)
class LedgerServiceImplTest {

    private static final String USDT = "USDT";

    @Mock
    private AccountMapper accountMapper;
    @Mock
    private LedgerEntryMapper ledgerEntryMapper;
    @Mock
    private LedgerPostingMapper ledgerPostingMapper;

    private SimpleMeterRegistry meterRegistry;
    private LedgerServiceImpl service;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        service = new LedgerServiceImpl(accountMapper, ledgerEntryMapper, ledgerPostingMapper, meterRegistry);
    }

    @Test
    void 借贷不平应抛异常且不落库() {
        LedgerGroup group = new LedgerGroup(LedgerConsts.BizType.TRANSFER, "TR-1", List.of(
                posting(1L, Direction.DEBIT, "100"),
                posting(1L, Direction.CREDIT, "99")));

        assertThatThrownBy(() -> service.post(group))
                .isInstanceOf(UnbalancedLedgerException.class)
                .hasMessageContaining("借贷不平");

        // 校验在事务的最前面：entry / posting / 余额更新一条都不能发出
        verifyNoInteractions(ledgerEntryMapper, ledgerPostingMapper, accountMapper);
        // 资损告警指标必须 +1，非 0 即需人工介入
        assertThat(meterRegistry.get("ledger.unbalanced").counter().count()).isEqualTo(1.0);
    }

    @Test
    void 平衡分录应落两组明细并按版本号回写余额() {
        when(accountMapper.selectByIdForUpdate(1L)).thenReturn(account(1L, "100", "0", 7L));
        when(accountMapper.selectByIdForUpdate(2L)).thenReturn(account(2L, "50", "0", 3L));
        when(ledgerEntryMapper.insert(any(LedgerEntry.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, LedgerEntry.class).setId(42L);
            return 1;
        });
        when(ledgerPostingMapper.insertBatch(anyList())).thenReturn(2);
        when(accountMapper.updateBalance(any(), any(), any(), any())).thenReturn(1);

        // 故意把 account 2 的分录写在前面：加锁仍必须按 account_id 升序
        LedgerGroup group = new LedgerGroup(LedgerConsts.BizType.TRANSFER, "TR-2", List.of(
                posting(2L, Direction.CREDIT, "30"),
                posting(1L, Direction.DEBIT, "30")));

        LedgerEntry entry = service.post(group);

        assertThat(entry.getBizNo()).isEqualTo("TR-2");
        assertThat(entry.getStatus()).isEqualTo(LedgerConsts.EntryStatus.SUCCESS);

        InOrder lockOrder = inOrder(accountMapper);
        lockOrder.verify(accountMapper).selectByIdForUpdate(1L);
        lockOrder.verify(accountMapper).selectByIdForUpdate(2L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerPosting>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        verify(ledgerPostingMapper).insertBatch(rowsCaptor.capture());
        List<LedgerPosting> rows = rowsCaptor.getValue();
        assertThat(rows).hasSize(2);
        // 明细顺序与入参一致：先 account 2（50 -> 80），再 account 1（100 -> 70）
        assertThat(rows.get(0).getEntryId()).isEqualTo(42L);
        assertThat(rows.get(0).getAccountId()).isEqualTo(2L);
        assertThat(rows.get(0).getBalanceAfter()).isEqualByComparingTo("80");
        assertThat(rows.get(1).getAccountId()).isEqualTo(1L);
        assertThat(rows.get(1).getBalanceAfter()).isEqualByComparingTo("70");

        verify(accountMapper).updateBalance(eq(1L), amount("70"), amount("0"), eq(7L));
        verify(accountMapper).updateBalance(eq(2L), amount("80"), amount("0"), eq(3L));
    }

    @Test
    void uk_biz命中时应返回原分录且不再动余额() {
        LedgerEntry existing = new LedgerEntry();
        existing.setId(99L);
        existing.setEntryNo("LE-existing");
        existing.setBizType(LedgerConsts.BizType.TRANSFER);
        existing.setBizNo("TR-3");

        when(ledgerEntryMapper.insert(any(LedgerEntry.class)))
                .thenThrow(new DuplicateKeyException("uk_biz duplicated"));
        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.TRANSFER, "TR-3")).thenReturn(existing);

        LedgerEntry result = service.post(new LedgerGroup(LedgerConsts.BizType.TRANSFER, "TR-3", List.of(
                posting(1L, Direction.DEBIT, "30"),
                posting(2L, Direction.CREDIT, "30"))));

        assertThat(result).isSameAs(existing);
        verifyNoInteractions(accountMapper);
        verify(ledgerPostingMapper, never()).insertBatch(anyList());
    }

    @Test
    void 余额不足应拦截且不写明细不回写余额() {
        when(accountMapper.selectByIdForUpdate(1L)).thenReturn(account(1L, "10", "0", 1L));
        when(accountMapper.selectByIdForUpdate(2L)).thenReturn(account(2L, "0", "0", 1L));
        when(ledgerEntryMapper.insert(any(LedgerEntry.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, LedgerEntry.class).setId(7L);
            return 1;
        });

        LedgerGroup group = new LedgerGroup(LedgerConsts.BizType.TRANSFER, "TR-4", List.of(
                posting(1L, Direction.DEBIT, "30"),
                posting(2L, Direction.CREDIT, "30")));

        assertThatThrownBy(() -> service.post(group))
                .isInstanceOf(LedgerPostingException.class)
                .hasMessageContaining("余额不足");

        verify(ledgerPostingMapper, never()).insertBatch(anyList());
        verify(accountMapper, never()).updateBalance(any(), any(), any(), any());
    }

    @Test
    void 分录币种与账户币种不一致应拦截() {
        // account 2 是 ETH 账户，却收到一条 USDT 分录；整组按 USDT 来看是平的，
        // 所以能走到账户校验这一层，验证不会把 USDT 记进 ETH 账户
        when(accountMapper.selectByIdForUpdate(1L)).thenReturn(account(1L, "100", "0", 1L));
        when(accountMapper.selectByIdForUpdate(2L)).thenReturn(account(2L, "100", "0", 1L, "ETH"));
        when(ledgerEntryMapper.insert(any(LedgerEntry.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, LedgerEntry.class).setId(8L);
            return 1;
        });

        LedgerGroup group = new LedgerGroup(LedgerConsts.BizType.TRANSFER, "TR-5", List.of(
                posting(1L, Direction.DEBIT, "30"),
                posting(2L, Direction.CREDIT, "30")));

        assertThatThrownBy(() -> service.post(group))
                .isInstanceOf(LedgerPostingException.class)
                .hasMessageContaining("币种");

        verify(ledgerPostingMapper, never()).insertBatch(anyList());
        verify(accountMapper, never()).updateBalance(any(), any(), any(), any());
    }

    @Test
    void 冲正_写入方向相反的分录并指向原分录() {
        LedgerEntry original = new LedgerEntry();
        original.setId(7L);
        original.setEntryNo("LE7");
        original.setBizType(LedgerConsts.BizType.FREEZE);
        original.setBizNo("ORD-1");

        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.FREEZE, "ORD-1")).thenReturn(original);
        when(ledgerPostingMapper.selectByEntryId(7L)).thenReturn(List.of(
                postingRow(11L, "DEBIT", "30", "AVAILABLE"),
                postingRow(11L, "CREDIT", "30", "FROZEN")));
        when(accountMapper.selectByIdForUpdate(11L)).thenReturn(account(11L, "100", "30", 2L));
        when(ledgerEntryMapper.insert(any(LedgerEntry.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, LedgerEntry.class).setId(9L);
            return 1;
        });
        when(ledgerPostingMapper.insertBatch(anyList())).thenReturn(2);
        when(accountMapper.updateBalance(any(), any(), any(), any())).thenReturn(1);

        LedgerEntry reversal = service.reverse(LedgerConsts.BizType.FREEZE, "ORD-1");

        assertThat(reversal.getBizType()).isEqualTo(LedgerConsts.BizType.REVERSE);
        assertThat(reversal.getBizNo()).isEqualTo("REV:LE7");
        assertThat(reversal.getReverseOf()).isEqualTo(7L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerPosting>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        verify(ledgerPostingMapper).insertBatch(rowsCaptor.capture());
        List<LedgerPosting> rows = rowsCaptor.getValue();
        // 原：AVAILABLE DEBIT 30 / FROZEN CREDIT 30 → 冲正：AVAILABLE CREDIT / FROZEN DEBIT
        assertThat(rows.get(0).getDirection()).isEqualTo("CREDIT");
        assertThat(rows.get(0).getBalanceType()).isEqualTo("AVAILABLE");
        assertThat(rows.get(0).getBalanceAfter()).isEqualByComparingTo("130");
        assertThat(rows.get(1).getDirection()).isEqualTo("DEBIT");
        assertThat(rows.get(1).getBalanceType()).isEqualTo("FROZEN");
        assertThat(rows.get(1).getBalanceAfter()).isEqualByComparingTo("0");

        verify(accountMapper).updateBalance(eq(11L), amount("130"), amount("0"), eq(2L));
    }

    @Test
    void 冲正_允许余额扣成负数_平台账户本来就允许负() {
        LedgerEntry original = new LedgerEntry();
        original.setId(8L);
        original.setEntryNo("LE8");
        original.setBizType(LedgerConsts.BizType.DEPOSIT);
        original.setBizNo("DEP-1");

        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.DEPOSIT, "DEP-1")).thenReturn(original);
        when(ledgerPostingMapper.selectByEntryId(8L)).thenReturn(List.of(
                postingRow(11L, "CREDIT", "100", "AVAILABLE"),
                postingRow(99L, "DEBIT", "100", "AVAILABLE")));

        // 用户已把 70 提走，只剩 30；冲正 100 后应为 -70 —— 必须放行
        when(accountMapper.selectByIdForUpdate(11L)).thenReturn(account(11L, "30", "0", 1L));
        Account platform = account(99L, "-100", "0", 1L);
        platform.setAccountType(LedgerConsts.AccountType.PLATFORM);
        when(accountMapper.selectByIdForUpdate(99L)).thenReturn(platform);

        when(ledgerEntryMapper.insert(any(LedgerEntry.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, LedgerEntry.class).setId(10L);
            return 1;
        });
        when(ledgerPostingMapper.insertBatch(anyList())).thenReturn(2);
        when(accountMapper.updateBalance(any(), any(), any(), any())).thenReturn(1);

        service.reverse(LedgerConsts.BizType.DEPOSIT, "DEP-1");

        verify(accountMapper).updateBalance(eq(11L), amount("-70"), amount("0"), eq(1L));
        // 平台负债：-100 + 100 = 0
        verify(accountMapper).updateBalance(eq(99L), amount("0"), amount("0"), eq(1L));
    }

    @Test
    void 冲正_原分录不存在应报错且不落库() {
        assertThatThrownBy(() -> service.reverse(LedgerConsts.BizType.FREEZE, "NOT-EXIST"))
                .isInstanceOf(LedgerPostingException.class)
                .hasMessageContaining("原分录不存在");

        verify(ledgerEntryMapper, never()).insert(any(LedgerEntry.class));
        verify(ledgerPostingMapper, never()).insertBatch(anyList());
    }

    @Test
    void 提币失败应反查冻结分录并自动解冻() {
        LedgerEntry freeze = new LedgerEntry();
        freeze.setId(20L);
        freeze.setEntryNo("LE20");
        freeze.setBizType(LedgerConsts.BizType.FREEZE);
        freeze.setBizNo("WD1");

        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.UNFREEZE, "WD1")).thenReturn(null);
        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.FREEZE, "WD1")).thenReturn(freeze);
        when(ledgerPostingMapper.selectByEntryId(20L)).thenReturn(List.of(
                postingRow(11L, "DEBIT", "30", "AVAILABLE"),
                postingRow(11L, "CREDIT", "30", "FROZEN")));
        when(accountMapper.selectByIdForUpdate(11L)).thenReturn(account(11L, "70", "30", 4L));
        when(ledgerEntryMapper.insert(any(LedgerEntry.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, LedgerEntry.class).setId(21L);
            return 1;
        });
        when(ledgerPostingMapper.insertBatch(anyList())).thenReturn(2);
        when(accountMapper.updateBalance(any(), any(), any(), any())).thenReturn(1);

        LedgerEntry refund = service.refundWithdrawFreeze("WD1");

        assertThat(refund.getBizType()).isEqualTo(LedgerConsts.BizType.UNFREEZE);
        assertThat(refund.getBizNo()).isEqualTo("WD1_REFUND");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerPosting>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        verify(ledgerPostingMapper).insertBatch(rowsCaptor.capture());
        List<LedgerPosting> rows = rowsCaptor.getValue();
        assertThat(rows.get(0).getDirection()).isEqualTo("DEBIT");
        assertThat(rows.get(0).getBalanceType()).isEqualTo("FROZEN");
        assertThat(rows.get(0).getBalanceAfter()).isEqualByComparingTo("0");
        assertThat(rows.get(1).getDirection()).isEqualTo("CREDIT");
        assertThat(rows.get(1).getBalanceType()).isEqualTo("AVAILABLE");
        assertThat(rows.get(1).getBalanceAfter()).isEqualByComparingTo("100");

        verify(accountMapper).updateBalance(eq(11L), amount("100"), amount("0"), eq(4L));
    }

    @Test
    void 提币无冻结分录时无需解冻() {
        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.UNFREEZE, "WD2")).thenReturn(null);
        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.FREEZE, "WD2")).thenReturn(null);

        assertThat(service.refundWithdrawFreeze("WD2")).isNull();

        verify(ledgerEntryMapper, never()).insert(any(LedgerEntry.class));
        verify(ledgerPostingMapper, never()).insertBatch(anyList());
        verifyNoInteractions(accountMapper);
    }

    @Test
    void 已手工解冻时跳过自动补偿避免重复释放() {
        LedgerEntry manual = new LedgerEntry();
        manual.setEntryNo("LE-MANUAL");
        manual.setBizType(LedgerConsts.BizType.UNFREEZE);
        manual.setBizNo("WD3");
        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.UNFREEZE, "WD3")).thenReturn(manual);

        LedgerEntry result = service.refundWithdrawFreeze("WD3");

        assertThat(result).isSameAs(manual);
        verify(ledgerEntryMapper, never()).selectByBiz(LedgerConsts.BizType.FREEZE, "WD3");
        verify(ledgerEntryMapper, never()).insert(any(LedgerEntry.class));
        verifyNoInteractions(accountMapper);
    }

    @Test
    void 提币成功结算应扣减冻结并恢复平台负债() {
        LedgerEntry freeze = new LedgerEntry();
        freeze.setId(30L);
        freeze.setEntryNo("LE30");
        freeze.setBizType(LedgerConsts.BizType.FREEZE);
        freeze.setBizNo("WD4");

        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.FREEZE, "WD4")).thenReturn(freeze);
        when(ledgerPostingMapper.selectByEntryId(30L)).thenReturn(List.of(
                postingRow(11L, "DEBIT", "30", "AVAILABLE"),
                postingRow(11L, "CREDIT", "30", "FROZEN")));
        when(accountMapper.selectByIdForUpdate(11L)).thenReturn(account(11L, "70", "30", 4L));
        when(accountMapper.selectByIdForUpdate(900101L)).thenReturn(account(900101L, "0", "0", 0L));
        when(ledgerEntryMapper.insert(any(LedgerEntry.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, LedgerEntry.class).setId(31L);
            return 1;
        });
        when(ledgerPostingMapper.insertBatch(anyList())).thenReturn(2);
        when(accountMapper.updateBalance(any(), any(), any(), any())).thenReturn(1);

        LedgerEntry settle = service.settleWithdraw("WD4", 900101L);

        assertThat(settle.getBizType()).isEqualTo(LedgerConsts.BizType.WITHDRAW);
        assertThat(settle.getBizNo()).isEqualTo("WD4");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerPosting>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        verify(ledgerPostingMapper).insertBatch(rowsCaptor.capture());
        List<LedgerPosting> rows = rowsCaptor.getValue();
        assertThat(rows.get(0).getAccountId()).isEqualTo(11L);
        assertThat(rows.get(0).getDirection()).isEqualTo("DEBIT");
        assertThat(rows.get(0).getBalanceType()).isEqualTo("FROZEN");
        assertThat(rows.get(0).getBalanceAfter()).isEqualByComparingTo("0");
        assertThat(rows.get(1).getAccountId()).isEqualTo(900101L);
        assertThat(rows.get(1).getDirection()).isEqualTo("CREDIT");
        assertThat(rows.get(1).getBalanceType()).isEqualTo("AVAILABLE");
        assertThat(rows.get(1).getBalanceAfter()).isEqualByComparingTo("30");

        verify(accountMapper).updateBalance(eq(11L), amount("70"), amount("0"), eq(4L));
        verify(accountMapper).updateBalance(eq(900101L), amount("30"), amount("0"), eq(0L));
    }

    @Test
    void 提币手续费扣减_用户可用减少_平台手续费收入增加() {
        when(accountMapper.selectByIdForUpdate(11L)).thenReturn(account(11L, "100", "0", 4L));
        when(accountMapper.selectByIdForUpdate(900102L)).thenReturn(account(900102L, "0", "0", 0L));
        when(ledgerEntryMapper.insert(any(LedgerEntry.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, LedgerEntry.class).setId(41L);
            return 1;
        });
        when(ledgerPostingMapper.insertBatch(anyList())).thenReturn(2);
        when(accountMapper.updateBalance(any(), any(), any(), any())).thenReturn(1);

        LedgerEntry entry = service.chargeWithdrawFee("WD5", 11L, 900102L, new BigDecimal("1"), USDT);

        assertThat(entry.getBizType()).isEqualTo(LedgerConsts.BizType.FEE);
        assertThat(entry.getBizNo()).isEqualTo("WD5");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerPosting>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        verify(ledgerPostingMapper).insertBatch(rowsCaptor.capture());
        List<LedgerPosting> rows = rowsCaptor.getValue();
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).getAccountId()).isEqualTo(11L);
        assertThat(rows.get(0).getDirection()).isEqualTo("DEBIT");
        assertThat(rows.get(0).getBalanceType()).isEqualTo("AVAILABLE");
        assertThat(rows.get(0).getAmount()).isEqualByComparingTo("1");
        assertThat(rows.get(0).getBalanceAfter()).isEqualByComparingTo("99");
        assertThat(rows.get(1).getAccountId()).isEqualTo(900102L);
        assertThat(rows.get(1).getDirection()).isEqualTo("CREDIT");
        assertThat(rows.get(1).getBalanceType()).isEqualTo("AVAILABLE");
        assertThat(rows.get(1).getAmount()).isEqualByComparingTo("1");
        assertThat(rows.get(1).getBalanceAfter()).isEqualByComparingTo("1");

        verify(accountMapper).updateBalance(eq(11L), amount("99"), amount("0"), eq(4L));
        verify(accountMapper).updateBalance(eq(900102L), amount("1"), amount("0"), eq(0L));
    }

    @Test
    void 提币手续费非正数应拒绝且不落库() {
        assertThatThrownBy(() -> service.chargeWithdrawFee("WD6", 11L, 900102L, BigDecimal.ZERO, USDT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("手续费必须为正数");
        assertThatThrownBy(() -> service.chargeWithdrawFee("WD6", 11L, 900102L, null, USDT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("手续费必须为正数");
        verifyNoInteractions(accountMapper, ledgerEntryMapper, ledgerPostingMapper);
    }

    @Test
    void 提币失败冲正手续费_方向对调_不再扣用户可用() {
        LedgerEntry feeEntry = new LedgerEntry();
        feeEntry.setId(50L);
        feeEntry.setEntryNo("LE50");
        feeEntry.setBizType(LedgerConsts.BizType.FEE);
        feeEntry.setBizNo("WD7");

        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.FEE, "WD7")).thenReturn(feeEntry);
        when(ledgerPostingMapper.selectByEntryId(50L)).thenReturn(List.of(
                postingRow(11L, "DEBIT", "1", "AVAILABLE"),
                postingRow(900102L, "CREDIT", "1", "AVAILABLE")));
        when(accountMapper.selectByIdForUpdate(11L)).thenReturn(account(11L, "99", "0", 5L));
        when(accountMapper.selectByIdForUpdate(900102L)).thenReturn(account(900102L, "1", "0", 2L));
        when(ledgerEntryMapper.insert(any(LedgerEntry.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, LedgerEntry.class).setId(51L);
            return 1;
        });
        when(ledgerPostingMapper.insertBatch(anyList())).thenReturn(2);
        when(accountMapper.updateBalance(any(), any(), any(), any())).thenReturn(1);

        LedgerEntry reversal = service.refundWithdrawFee("WD7");

        assertThat(reversal.getBizType()).isEqualTo(LedgerConsts.BizType.REVERSE);
        assertThat(reversal.getBizNo()).isEqualTo("REV:LE50");
        assertThat(reversal.getReverseOf()).isEqualTo(50L);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerPosting>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        verify(ledgerPostingMapper).insertBatch(rowsCaptor.capture());
        List<LedgerPosting> rows = rowsCaptor.getValue();
        assertThat(rows.get(0).getAccountId()).isEqualTo(11L);
        assertThat(rows.get(0).getDirection()).isEqualTo("CREDIT");
        assertThat(rows.get(0).getBalanceType()).isEqualTo("AVAILABLE");
        assertThat(rows.get(0).getBalanceAfter()).isEqualByComparingTo("100");
        assertThat(rows.get(1).getAccountId()).isEqualTo(900102L);
        assertThat(rows.get(1).getDirection()).isEqualTo("DEBIT");
        assertThat(rows.get(1).getBalanceType()).isEqualTo("AVAILABLE");
        assertThat(rows.get(1).getBalanceAfter()).isEqualByComparingTo("0");

        verify(accountMapper).updateBalance(eq(11L), amount("100"), amount("0"), eq(5L));
        verify(accountMapper).updateBalance(eq(900102L), amount("0"), amount("0"), eq(2L));
    }

    @Test
    void 无手续费分录时冲正返回null且不落库() {
        when(ledgerEntryMapper.selectByBiz(LedgerConsts.BizType.FEE, "WD8")).thenReturn(null);

        assertThat(service.refundWithdrawFee("WD8")).isNull();

        verify(ledgerEntryMapper, never()).insert(any(LedgerEntry.class));
        verifyNoInteractions(accountMapper);
    }

    private static LedgerPosting postingRow(long accountId, String direction,
                                            String amount, String balanceType) {
        LedgerPosting row = new LedgerPosting();
        row.setAccountId(accountId);
        row.setDirection(direction);
        row.setAmount(new BigDecimal(amount));
        row.setCurrency(USDT);
        row.setBalanceType(balanceType);
        return row;
    }

    private static Posting posting(long accountId, Direction direction, String amount) {
        return new Posting(accountId, direction, new BigDecimal(amount), USDT, BalanceType.AVAILABLE);
    }

    private static Account account(long id, String available, String frozen, long version) {
        return account(id, available, frozen, version, USDT);
    }

    private static Account account(long id, String available, String frozen, long version, String currency) {
        Account account = new Account();
        account.setId(id);
        account.setUserId(1000L + id);
        account.setAccountType("SPOT");
        account.setCurrency(currency);
        account.setAvailable(new BigDecimal(available));
        account.setFrozen(new BigDecimal(frozen));
        account.setVersion(version);
        return account;
    }

    private static BigDecimal amount(String value) {
        return argThat(actual -> actual != null && actual.compareTo(new BigDecimal(value)) == 0);
    }
}
