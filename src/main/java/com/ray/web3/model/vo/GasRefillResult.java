package com.ray.web3.model.vo;

import java.math.BigInteger;

/**
 * Gas 水位补充执行结果（第 6 周 Day 3-4）
 * <p>
 * outcome 取值：DISABLED / CONFIG_ERROR / NO_DEFICIT / IN_FLIGHT /
 * SOURCE_INSUFFICIENT / SKIPPED / BROADCAST / INIT_PENDING / FAILED。
 *
 * @param outcome    本轮结论
 * @param refillNo   补充单号（未生成时为空）
 * @param txHash     链上交易哈希（广播成功后）
 * @param amountWei  本次补充金额（wei）
 * @param deficitWei 水位缺口（wei）
 * @param message    说明/失败原因
 */
public record GasRefillResult(String outcome,
                              String refillNo,
                              String txHash,
                              BigInteger amountWei,
                              BigInteger deficitWei,
                              String message) {
}