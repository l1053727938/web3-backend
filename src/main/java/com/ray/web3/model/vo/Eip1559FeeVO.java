package com.ray.web3.model.vo;

import java.math.BigInteger;

/**
 * EIP-1559 费用建议（第 6 周 Day 1-2）
 *
 * @param baseFeeWei          最新区块基础费（wei，会被销毁）
 * @param priorityFeeWei      节点建议的验证者小费（wei）
 * @param maxFeePerGasWei     单价上限 = 2 × baseFee + priorityFee（wei）
 */
public record Eip1559FeeVO(BigInteger baseFeeWei,
                           BigInteger priorityFeeWei,
                           BigInteger maxFeePerGasWei) {
}