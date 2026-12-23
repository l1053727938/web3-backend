package com.ray.web3.service.impl;

import com.ray.web3.config.DepositConsumerProperties;
import com.ray.web3.config.DepositProperties;
import com.ray.web3.config.WithdrawProperties;
import com.ray.web3.consts.LedgerConsts;
import com.ray.web3.consts.PatternConsts;
import com.ray.web3.exception.LedgerPostingException;
import com.ray.web3.ledger.mapper.AccountMapper;
import com.ray.web3.model.entity.Account;
import com.ray.web3.model.entity.WithdrawRecord;
import com.ray.web3.service.Erc20WithdrawService;
import com.ray.web3.service.LedgerAccountService;
import com.ray.web3.service.LedgerService;
import com.ray.web3.service.TokenMetadataService;
import com.ray.web3.service.WithdrawApplyService;
import com.ray.web3.util.MoneyUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Locale;

/**
 * 用户提币申请编排实现（第 5 周：提币冻结链路）
 * <p>
 * 顺序：解析账户/金额 → 落 INIT → 账本冻结 → 签名广播。
 * <ul>
 *   <li><b>先落 INIT 再冻结</b>：冻结失败时记录转 FAILED，退款扫描器会把它当作
 *       “无冻结分录”直接置 REFUNDED；不会出现“有冻结、无提币记录”的孤儿资金。</li>
 *   <li><b>冻结失败不广播</b>：避免出现“链上已转出、账本没扣钱”。</li>
 *   <li><b>广播结果不确定保留 INIT</b>：由 INIT 接管按链上事实判定，失败后自动解冻。</li>
 * </ul>
 * 本类不包事务：账本与业务是两个连接池/事务管理器，跨池原子提交不成立；
 * 每一步靠幂等键与状态机补偿，而不是分布式事务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "web3.withdraw", name = "enabled", havingValue = "true")
public class WithdrawApplyServiceImpl implements WithdrawApplyService {

    private final Erc20WithdrawService withdrawService;
    private final LedgerService ledgerService;
    private final LedgerAccountService ledgerAccountService;
    private final AccountMapper accountMapper;
    private final TokenMetadataService tokenMetadataService;
    private final DepositProperties depositProperties;
    private final DepositConsumerProperties consumerProperties;
    private final WithdrawProperties withdrawProperties;

    @Override
    public WithdrawRecord apply(long userId, String tokenContract, String recipient,
                                BigInteger rawValue, String currency) {
        return apply(userId, tokenContract, recipient, rawValue, BigInteger.ZERO, currency);
    }

    @Override
    public WithdrawRecord apply(long userId, String tokenContract, String recipient,
                                BigInteger rawValue, BigInteger feeRaw, String currency) {
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正数");
        }
        if (rawValue == null || rawValue.signum() <= 0) {
            throw new IllegalArgumentException("提币金额必须为正整数（最小单位）");
        }
        BigInteger normalizedFeeRaw = feeRaw == null ? BigInteger.ZERO : feeRaw;
        if (normalizedFeeRaw.signum() < 0) {
            throw new IllegalArgumentException("提币手续费不能为负数: " + normalizedFeeRaw);
        }
        if (normalizedFeeRaw.compareTo(rawValue) >= 0) {
            throw new IllegalArgumentException("提币手续费必须小于申请总额: rawValue=" + rawValue
                    + ", feeRaw=" + normalizedFeeRaw);
        }
        BigInteger netRaw = rawValue.subtract(normalizedFeeRaw);

        String contract = normalizeContract(tokenContract);
        String normalizedCurrency = normalizeCurrency(currency);
        requireCurrencyMatchesContract(contract, normalizedCurrency);
        requirePlatformAccountSupports(normalizedCurrency);
        if (normalizedFeeRaw.signum() > 0) {
            requireFeeAccountSupports(normalizedCurrency);
        }

        int decimals = tokenMetadataService.decimals(contract);
        if (decimals < 0 || decimals > 18) {
            throw new IllegalArgumentException("代币精度不支持提币: contract=" + contract
                    + ", decimals=" + decimals);
        }
        BigDecimal grossAmount = MoneyUtils.toDisplay(rawValue, decimals);
        BigDecimal feeAmount = normalizedFeeRaw.signum() == 0
                ? BigDecimal.ZERO
                : MoneyUtils.toDisplay(normalizedFeeRaw, decimals);
        BigDecimal netAmount = MoneyUtils.toDisplay(netRaw, decimals);
        if (grossAmount.signum() <= 0 || netAmount.signum() <= 0) {
            throw new IllegalArgumentException("提币金额/扣费后净额换算后必须大于 0: raw=" + rawValue
                    + ", feeRaw=" + normalizedFeeRaw + ", decimals=" + decimals);
        }

        long accountId = resolveAccountId(userId, normalizedCurrency);
        // 链上只转净额，手续费单独落 fee 列并由账本 FEE 分录入平台手续费账户
        WithdrawRecord record = withdrawService.prepareWithdraw(contract, recipient, netRaw, feeAmount);

        try {
            ledgerService.freeze(record.getWithdrawNo(), accountId, netAmount, normalizedCurrency);
        } catch (RuntimeException freezeError) {
            // 冻结失败 = 用户余额不足或账本不可用：标记 FAILED、回拨 Nonce，绝不广播
            try {
                withdrawService.abortPrepared(record, "账本冻结失败: " + freezeError.getMessage());
            } catch (RuntimeException abortError) {
                freezeError.addSuppressed(abortError);
            }
            if (freezeError instanceof LedgerPostingException) {
                // 保留余额不足/币种不符等账本异常，让全局异常处理返回明确的业务错误码
                throw freezeError;
            }
            throw new IllegalStateException("提币冻结失败，未广播: " + freezeError.getMessage(), freezeError);
        }

        if (normalizedFeeRaw.signum() > 0) {
            long platformFeeAccountId = withdrawProperties.getPlatformFeeAccountId();
            try {
                ledgerService.chargeWithdrawFee(record.getWithdrawNo(), accountId,
                        platformFeeAccountId, feeAmount, normalizedCurrency);
            } catch (RuntimeException feeError) {
                // 手续费扣减失败：先释放刚冻结的净额，再放弃记录；若释放也失败，记录已是 FAILED，
                // 退款扫描器会按 (UNFREEZE, withdrawNo_REFUND) 幂等重试，不会卡死也不会重复退
                try {
                    ledgerService.refundWithdrawFreeze(record.getWithdrawNo());
                } catch (RuntimeException refundError) {
                    feeError.addSuppressed(refundError);
                }
                try {
                    withdrawService.abortPrepared(record, "账本手续费扣减失败: " + feeError.getMessage());
                } catch (RuntimeException abortError) {
                    feeError.addSuppressed(abortError);
                }
                if (feeError instanceof LedgerPostingException) {
                    throw feeError;
                }
                throw new IllegalStateException("提币手续费扣减失败，未广播: " + feeError.getMessage(), feeError);
            }
        }

        log.info("[withdraw-apply] 冻结{}成功，开始广播 withdrawNo={} userId={} accountId={} gross={} fee={} net={} {}",
                normalizedFeeRaw.signum() > 0 ? "并扣手续费" : "",
                record.getWithdrawNo(), userId, accountId, grossAmount.toPlainString(),
                feeAmount.toPlainString(), netAmount.toPlainString(), normalizedCurrency);
        return withdrawService.broadcastPrepared(record);
    }

    private long resolveAccountId(long userId, String currency) {
        String accountType = consumerProperties.getUserAccountType();
        if (accountType == null || accountType.isBlank()) {
            accountType = LedgerConsts.AccountType.SPOT;
        }
        ledgerAccountService.ensureAccount(userId, accountType, currency);
        Account account = accountMapper.selectByUserTypeCurrency(userId, accountType, currency);
        if (account == null) {
            throw new IllegalStateException("用户账户不存在且开户失败: userId=" + userId
                    + ", type=" + accountType + ", currency=" + currency);
        }
        return account.getId();
    }

    private void requireCurrencyMatchesContract(String contract, String currency) {
        String configured = depositProperties.getTokenSymbols().get(contract);
        if (configured == null || configured.isBlank()) {
            // 提币必须走合约白名单：未配置的合约无法确认币种/精度，宁可不提
            throw new IllegalArgumentException("合约未配置币种，禁止提币: " + contract);
        }
        if (!configured.equalsIgnoreCase(currency)) {
            throw new IllegalArgumentException("币种与合约不匹配: contract=" + contract
                    + ", configured=" + configured + ", request=" + currency);
        }
    }

    /**
     * 结算会把平台代收负债账户加回来；该账户必须是本币种，否则要等链上广播成功后
     * 才发现结算永远失败（用户冻结余额卡死）。在冻结/广播前就拦掉。
     */
    private void requirePlatformAccountSupports(String currency) {
        long platformAccountId = consumerProperties.getPlatformLiabilityAccountId();
        if (platformAccountId <= 0) {
            throw new IllegalStateException(
                    "未配置 web3.deposit.consumer.platform-liability-account-id");
        }
        Account platform = accountMapper.selectById(platformAccountId);
        if (platform == null || !currency.equalsIgnoreCase(platform.getCurrency())) {
            throw new IllegalStateException("平台负债账户币种不匹配，暂不支持该币种提币: platformId="
                    + platformAccountId + ", platformCurrency="
                    + (platform == null ? "NONE" : platform.getCurrency())
                    + ", request=" + currency);
        }
    }

    /**
     * 手续费扣减前校验平台手续费账户：必须是 PLATFORM 账户且币种一致。
     * 否则会在冻结净额之后才发现 FEE 分录记不进，徒增一次补偿；提前拦掉。
     */
    private void requireFeeAccountSupports(String currency) {
        long feeAccountId = withdrawProperties.getPlatformFeeAccountId();
        if (feeAccountId <= 0) {
            throw new IllegalStateException("未配置 web3.withdraw.platform-fee-account-id");
        }
        Account feeAccount = accountMapper.selectById(feeAccountId);
        if (feeAccount == null
                || !currency.equalsIgnoreCase(feeAccount.getCurrency())
                || !LedgerConsts.AccountType.PLATFORM.equalsIgnoreCase(feeAccount.getAccountType())) {
            throw new IllegalStateException("平台手续费账户不可用（须为同币种 PLATFORM 账户）: feeAccountId="
                    + feeAccountId + ", currency="
                    + (feeAccount == null ? "NONE" : feeAccount.getCurrency())
                    + ", accountType="
                    + (feeAccount == null ? "NONE" : feeAccount.getAccountType())
                    + ", request=" + currency);
        }
    }

    private static String normalizeContract(String tokenContract) {
        String value = tokenContract == null ? null : tokenContract.trim();
        if (!PatternConsts.isLooseAddress(value)) {
            throw new IllegalArgumentException("代币合约地址格式非法: " + tokenContract);
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static String normalizeCurrency(String currency) {
        if (currency == null || currency.isBlank()) {
            throw new IllegalArgumentException("币种不能为空");
        }
        return currency.trim().toUpperCase(Locale.ROOT);
    }
}