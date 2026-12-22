package com.ray.web3.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 归集配置（第 6 周 Day 5-6）
 * <p>
 * dust 三条件：金额达到下限、token 在白名单、单地址待归集币种数不超过上限。
 * 归集目标地址必须显式配置；默认关闭，避免误转用户地址资产。
 */
@Data
@ConfigurationProperties(prefix = "web3.sweep")
public class SweepProperties {

    /** 总开关；关闭时 Job/服务不自动执行（手动触发返回 DISABLED） */
    private boolean enabled = false;

    /** 归集目标地址（平台热钱包/归集账户），必填 */
    private String toAddress;

    /** 归集下限（展示精度，按代币 decimals 换算成 raw） */
    private BigDecimal minAmount = new BigDecimal("10");

    /**
     * 单地址待归集币种数上限：一个地址持有多种 token 时，逐币种归集会增加 gas；
     * 达到上限的地址本轮跳过，等人工/后续归并。
     */
    private int maxCurrenciesPerAddress = 3;

    /** 单轮最多扫描的充值地址数 */
    private int maxAddressesPerRun = 100;

    /** token 白名单（合约地址，大小写不敏感）；留空回退 web3.deposit.token-symbols 的合约集合 */
    private List<String> tokenWhitelist = new ArrayList<>();

    /** 自动归集扫描间隔(ms)，默认 1 小时 */
    private long intervalMs = 3_600_000L;

    /** 归集明细追踪间隔(ms) */
    private long trackIntervalMs = 60_000L;

    /** 单轮追踪明细数 */
    private int trackBatchSize = 100;

    /** 成功所需确认数；0=收据 status=0x1 即成功 */
    private long trackConfirmations = 12L;
}