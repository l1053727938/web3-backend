package com.ray.web3.util;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Gas 水位阈值公式单测（第 6 周 Day 1-2）
 */
class GasWaterLevelCalculatorTest {

    private static final BigInteger GWEI = BigInteger.valueOf(1_000_000_000L);

    @Test
    void 阈值等于笔数乘平均gas乘gasPrice() {
        BigInteger balance = new BigInteger("1000000000000000000"); // 1 ETH
        BigInteger result = GasWaterLevelCalculator.evaluate(
                balance, BigInteger.valueOf(20).multiply(GWEI),
                BigInteger.valueOf(60_000), 50).thresholdWei();

        // 50 × 60,000 × 20 gwei = 0.06 ETH
        assertThat(result).isEqualTo(new BigInteger("60000000000000000"));
    }

    @Test
    void 余额充足时缺口为零且不需要补充() {
        GasWaterLevelCalculator.Result result = GasWaterLevelCalculator.evaluate(
                new BigInteger("1000000000000000000"),
                BigInteger.valueOf(20).multiply(GWEI),
                BigInteger.valueOf(60_000), 50);

        assertThat(result.deficitWei()).isZero();
        assertThat(result.needsTopUp()).isFalse();
    }

    @Test
    void 余额不足时给出缺口并标记需要补充() {
        GasWaterLevelCalculator.Result result = GasWaterLevelCalculator.evaluate(
                new BigInteger("10000000000000000"), // 0.01 ETH
                BigInteger.valueOf(20).multiply(GWEI),
                BigInteger.valueOf(60_000), 50);

        assertThat(result.deficitWei()).isEqualTo(new BigInteger("50000000000000000"));
        assertThat(result.needsTopUp()).isTrue();
    }

    @Test
    void 非法参数应拒绝() {
        assertThatThrownBy(() -> GasWaterLevelCalculator.evaluate(
                BigInteger.ONE, BigInteger.ONE, BigInteger.ONE, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("targetWithdrawals");

        assertThatThrownBy(() -> GasWaterLevelCalculator.evaluate(
                BigInteger.ONE, BigInteger.valueOf(-1), BigInteger.ONE, 50))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("gasPriceWei");
    }
}