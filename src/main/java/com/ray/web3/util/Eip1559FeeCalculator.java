package com.ray.web3.util;

import java.math.BigInteger;

/**
 * EIP-1559（type-2）费用计算（第 6 周 Day 1-2）
 * <p>
 * 三个数字：
 * <ul>
 *   <li>{@code baseFee}：协议基础费，<b>被销毁</b>，不归验证者；</li>
 *   <li>{@code maxPriorityFeePerGas}：给验证者的小费，竞价用；</li>
 *   <li>{@code maxFeePerGas}：用户愿意支付的单价上限，常用估算
 *       {@code maxFee = 2 × baseFee + priorityFee}。</li>
 * </ul>
 * 红线：{@code maxFeePerGas < baseFee} 的交易<b>直接进不了块</b>；发送前必须拒绝。
 * <p>
 * 本类只做纯计算，不依赖 RPC/签名；实际 type-2 签名的重载留到第 7 周 Day 3-4，
 * 旧 legacy 调用方不受影响。
 */
public final class Eip1559FeeCalculator {

    private Eip1559FeeCalculator() {
    }

    /**
     * 按常用公式给出 type-2 费用建议。
     *
     * @param baseFeeWei     最新区块 baseFee（wei，>=0）
     * @param priorityFeeWei 建议小费（wei，>=0）
     */
    public static Fees suggest(BigInteger baseFeeWei, BigInteger priorityFeeWei) {
        requireNonNegative(baseFeeWei, "baseFeeWei");
        requireNonNegative(priorityFeeWei, "priorityFeeWei");
        BigInteger maxFeePerGas = baseFeeWei.multiply(BigInteger.TWO).add(priorityFeeWei);
        return new Fees(priorityFeeWei, maxFeePerGas);
    }

    /**
     * 发送前校验：{@code maxFeePerGas} 必须不小于当前 {@code baseFee}。
     *
     * @throws IllegalArgumentException 费用上限低于 baseFee，交易不可能被打包
     */
    public static void requireSendable(Fees fees, BigInteger currentBaseFeeWei) {
        if (fees == null) {
            throw new IllegalArgumentException("fees 不能为空");
        }
        requireNonNegative(currentBaseFeeWei, "currentBaseFeeWei");
        if (fees.maxFeePerGas().compareTo(currentBaseFeeWei) < 0) {
            throw new IllegalArgumentException("maxFeePerGas 小于 baseFee，交易无法进块: maxFee="
                    + fees.maxFeePerGas() + ", baseFee=" + currentBaseFeeWei);
        }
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
     * @param maxPriorityFeePerGas 给验证者的小费
     * @param maxFeePerGas         用户愿意支付的单价上限
     */
    public record Fees(BigInteger maxPriorityFeePerGas, BigInteger maxFeePerGas) {
    }
}