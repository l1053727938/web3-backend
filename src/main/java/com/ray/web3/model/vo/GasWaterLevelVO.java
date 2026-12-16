package com.ray.web3.model.vo;

import java.math.BigInteger;

/**
 * 热钱包 Gas 水位（第 6 周 Day 1-2）
 *
 * @param address          热钱包地址
 * @param balanceWei       当前 ETH 余额（wei）
 * @param gasPriceWei      当前 gas 单价（wei）
 * @param avgWithdrawGas   单笔提币平均 gas
 * @param targetWithdrawals 目标可支撑笔数 N
 * @param thresholdWei     目标水位 = N × avgGas × gasPrice（wei）
 * @param deficitWei       距目标水位缺口（wei），充足时为 0
 * @param needsTopUp       是否需要补充
 */
public record GasWaterLevelVO(String address,
                              BigInteger balanceWei,
                              BigInteger gasPriceWei,
                              BigInteger avgWithdrawGas,
                              int targetWithdrawals,
                              BigInteger thresholdWei,
                              BigInteger deficitWei,
                              boolean needsTopUp) {
}