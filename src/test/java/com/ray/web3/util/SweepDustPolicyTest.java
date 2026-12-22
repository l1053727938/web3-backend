package com.ray.web3.util;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 归集 dust 三条件单测（第 6 周 Day 5-6）
 */
class SweepDustPolicyTest {

    @Test
    void 三条件同时满足才归集() {
        assertThat(SweepDustPolicy.eligible(
                new BigInteger("100"), new BigInteger("10"), true, 1, 3)).isTrue();
    }

    @Test
    void 金额低于下限不归集() {
        assertThat(SweepDustPolicy.eligible(
                new BigInteger("9"), new BigInteger("10"), true, 1, 3)).isFalse();
    }

    @Test
    void 不在白名单不归集() {
        assertThat(SweepDustPolicy.eligible(
                new BigInteger("100"), new BigInteger("10"), false, 1, 3)).isFalse();
    }

    @Test
    void 单地址币种数达到上限不归集() {
        assertThat(SweepDustPolicy.eligible(
                new BigInteger("100"), new BigInteger("10"), true, 3, 3)).isFalse();
    }

    @Test
    void 非法参数应拒绝() {
        assertThatThrownBy(() -> SweepDustPolicy.eligible(null, BigInteger.ONE, true, 0, 3))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SweepDustPolicy.eligible(BigInteger.ONE, BigInteger.ONE, true, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}