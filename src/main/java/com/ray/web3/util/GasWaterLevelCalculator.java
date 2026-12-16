package com.ray.web3.util;

import java.math.BigInteger;

/**
 * Gas 水位阈值计算（第 6 周 Day 1-2）
 * <p>
 * 公式：{@code threshold = N × 单笔平均 gas × 当前 gasPrice}。
 * 水位是“热钱包的 ETH 还能支撑多少笔提币”的容量预警，不是精确账单：
 * <ul>
 *   <li>用平均 gas（ERC-20 transfer 约 5-6 万）而不是逐笔估算；</li>
 *   <li>gasPrice 用当前值/含安全系数的建议值，行情涨了阈值自然抬高；</li>
 *   <li>只做纯算术，便于单测与 Day 3-4 的补充 Job 复用。</li>
 * </ul>
 * 所有金额都是 wei（{@link BigInteger}），不引入浮点。
 */
public final class GasWaterLevelCalculator {

    private GasWaterLevelCalculator() {
    }

    /**
     * @param balanceWei       热钱包当前 ETH 余额（wei）
     * @param gasPriceWei      当前 gas 单价（wei）
     * @param avgWithdrawGas   单笔提币平均 gas
     * @param targetWithdrawals 目标可支撑笔数 N（>0）
     */
    public static Result evaluate(BigInteger balanceWei,
                                  BigInteger gasPriceWei,
                                  BigInteger avgWithdrawGas,
                                  int targetWithdrawals) {
        requireNonNegative(balanceWei, "balanceWei");
        requireNonNegative(gasPriceWei, "gasPriceWei");
        requireNonNegative(avgWithdrawGas, "avgWithdrawGas");
        if (targetWithdrawals <= 0) {
            throw new IllegalArgumentException("targetWithdrawals 必须为正数: " + targetWithdrawals);
        }

        BigInteger thresholdWei = avgWithdrawGas
                .multiply(BigInteger.valueOf(targetWithdrawals))
                .multiply(gasPriceWei);
        BigInteger deficitWei = thresholdWei.subtract(balanceWei).max(BigInteger.ZERO);
        return new Result(thresholdWei, deficitWei, deficitWei.signum() > 0);
    }

    private static void requireNonNegative(BigInteger value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        if (value.signum() < 0) {
            throw new IllegalArgumentException(name + " 不能为负: " + value);
        }
    }

    /**
     * @param thresholdWei 目标水位（wei）
     * @param deficitWei   距离目标水位的缺口（wei），余额充足时为 0
     * @param needsTopUp   是否需要补充
     */
    public record Result(BigInteger thresholdWei, BigInteger deficitWei, boolean needsTopUp) {
    }
}