package com.ray.web3.util;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * EIP-1559 费用公式单测（第 6 周 Day 1-2）
 */
class Eip1559FeeCalculatorTest {

    private static final BigInteger GWEI = BigInteger.valueOf(1_000_000_000L);

    @Test
    void maxFee等于两倍baseFee加priorityFee() {
        Eip1559FeeCalculator.Fees fees = Eip1559FeeCalculator.suggest(
                BigInteger.valueOf(20).multiply(GWEI),
                BigInteger.valueOf(2).multiply(GWEI));

        assertThat(fees.maxPriorityFeePerGas()).isEqualTo(new BigInteger("2000000000"));
        assertThat(fees.maxFeePerGas()).isEqualTo(new BigInteger("42000000000"));
    }

    @Test
    void maxFee不小于baseFee时可发送() {
        Eip1559FeeCalculator.Fees fees = Eip1559FeeCalculator.suggest(
                BigInteger.valueOf(20).multiply(GWEI),
                BigInteger.valueOf(2).multiply(GWEI));

        Eip1559FeeCalculator.requireSendable(fees, BigInteger.valueOf(20).multiply(GWEI));
    }

    @Test
    void maxFee低于baseFee时拒绝发送() {
        Eip1559FeeCalculator.Fees fees =
                new Eip1559FeeCalculator.Fees(BigInteger.ONE, BigInteger.TEN);

        assertThatThrownBy(() -> Eip1559FeeCalculator.requireSendable(
                fees, BigInteger.valueOf(20).multiply(GWEI)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无法进块");
    }

    @Test
    void 非法参数应拒绝() {
        assertThatThrownBy(() -> Eip1559FeeCalculator.suggest(null, BigInteger.ONE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("baseFeeWei");
        assertThatThrownBy(() -> Eip1559FeeCalculator.suggest(
                BigInteger.ONE, BigInteger.valueOf(-1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("priorityFeeWei");
    }
}