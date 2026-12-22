package com.ray.web3.util;

import java.math.BigInteger;

/**
 * 归集 dust 判定（第 6 周 Day 5-6）
 * <p>
 * 三条件同时满足才归集：
 * <ol>
 *   <li>{@code amount >= 归集下限}</li>
 *   <li>{@code token 在白名单}</li>
 *   <li>{@code 该地址待归集币种数 < 上限}（否则逐币种归集的 gas 反而更高）</li>
 * </ol>
 * 纯函数，便于单测；RPC/扫描逻辑在 SweepService。
 */
public final class SweepDustPolicy {

    private SweepDustPolicy() {
    }

    public static boolean eligible(BigInteger balanceRaw,
                                   BigInteger minAmountRaw,
                                   boolean tokenWhitelisted,
                                   int currenciesAtAddress,
                                   int maxCurrenciesPerAddress) {
        if (balanceRaw == null || minAmountRaw == null) {
            throw new IllegalArgumentException("balance/minAmount 不能为空");
        }
        if (balanceRaw.signum() < 0 || minAmountRaw.signum() < 0) {
            throw new IllegalArgumentException("balance/minAmount 不能为负");
        }
        if (maxCurrenciesPerAddress <= 0) {
            throw new IllegalArgumentException("maxCurrenciesPerAddress 必须为正数");
        }
        return tokenWhitelisted
                && balanceRaw.compareTo(minAmountRaw) >= 0
                && currenciesAtAddress < maxCurrenciesPerAddress;
    }
}