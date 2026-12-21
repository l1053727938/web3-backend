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

    /**
     * 全局限流：提币、补充、后续归集等所有批量发交易共用同一个令牌桶（QPS）。
     * 节点按 IP 限频，一次连发几十笔触发 429 会封掉热钱包整个出口；桶放在“发交易之前”。
     * <=0 表示不限流（仅本地调试）。
     */
    private int sendQps = 10;

    private WaterLevel waterLevel = new WaterLevel();

    private Refill refill = new Refill();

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

    /**
     * Gas 水位补充配置（第 6 周 Day 3-4）：从归集账户向热钱包转原生 ETH。
     * 默认关闭；必须显式配置归集账户私钥才可能发交易。
     */
    @Data
    public static class Refill {

        /** 总开关：关闭时 Job/服务不装配 */
        private boolean enabled = false;

        /** 归集账户私钥（0x+64 hex）：仅本地/测试网可直接配置，生产切 KMS */
        private String fromPrivateKey;

        /** 扫描间隔(ms)：默认 5 分钟 */
        private long intervalMs = 300_000L;

        /** 低于该补充金额就不发（避免补充额还不够覆盖一笔 gas） */
        private BigInteger minTopUpWei = new BigInteger("5000000000000000"); // 0.005 ETH

        /** 单次补充封顶，防配置/水位异常一次转走过多 */
        private BigInteger maxTopUpWei = new BigInteger("1000000000000000000"); // 1 ETH

        /** 原生转账 gas limit，固定 21000 */
        private long gasLimit = 21_000L;

        /** 补充交易追踪间隔(ms) */
        private long trackIntervalMs = 60_000L;

        /** 单轮追踪条数 */
        private int trackBatchSize = 100;

        /** 成功所需确认数；0=收据 status=0x1 即成功 */
        private long trackConfirmations = 12L;
    }
}