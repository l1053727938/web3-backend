package com.ray.web3.util;

import com.google.common.util.concurrent.RateLimiter;
import com.ray.web3.config.GasProperties;
import org.springframework.stereotype.Component;

/**
 * 全局发交易令牌桶（第 6 周 Day 3-4）
 * <p>
 * 提币、补充、后续归集等所有批量发送共用同一个 Guava {@link RateLimiter}。
 * 调用点必须在 {@code eth_sendRawTransaction} 之前 {@link #acquire()}，
 * 而不是放在任务调度层：任何入口进来的发送都要被平滑，否则一次 50 笔连发会触发节点 429，
 * 封的是热钱包整个出口，单笔重试救不了。
 * <p>
 * {@code web3.gas.send-qps <= 0} 时退化为不限流（仅本地调试）。
 */
@Component
public class TransactionSendLimiter {

    private final RateLimiter rateLimiter;

    public TransactionSendLimiter(GasProperties properties) {
        int qps = properties.getSendQps();
        this.rateLimiter = qps > 0 ? RateLimiter.create(qps) : null;
    }

    /** 阻塞直到拿到一个发送许可；未启用限流时立即返回 */
    public void acquire() {
        if (rateLimiter != null) {
            rateLimiter.acquire();
        }
    }
}