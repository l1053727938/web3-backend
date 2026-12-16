package com.ray.web3.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigInteger;

/**
 * Gas 水位与 EIP-1559 配置（第 6 周 Day 1-2）
 * <p>
 * 水位阈值不写死“0.1 ETH”，而是按“还能支撑 N 笔提币”折算：
 * {@code threshold = N × 单笔平均 gas × 当前 gasPrice}。
 * 这样 gasPrice 随行情变化时，阈值自动跟着变，不需要人工调绝对值。
 */
@Data
@ConfigurationProperties(prefix = "web3.gas")
public class GasProperties {

    private WaterLevel waterLevel = new WaterLevel();

    @Data
    public static class WaterLevel {

        /** 目标可支撑的提币笔数 N（默认 50 笔） */
        private int targetWithdrawals = 50;

        /**
         * ERC-20 transfer 单笔平均 gas：普通转账实测约 5-6 万；
         * 用平均值而不是逐笔估算，水位是容量预警，不追求单笔精确。
         */
        private BigInteger avgWithdrawGas = BigInteger.valueOf(60_000L);
    }
}