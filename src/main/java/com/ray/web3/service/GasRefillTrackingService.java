package com.ray.web3.service;

/**
 * Gas 补充交易追踪（第 6 周 Day 3-4）
 * <p>
 * 只扫 {@code gas_refill_tx.status='BROADCAST'}：按交易哈希查收据，确认数达标后
 * SUCCESS/FAILED；未出结果时回写 updated_at 心跳，防固定几笔占满批次队头。
 * 与提币追踪完全独立，不碰 {@code withdraw_record}。
 */
public interface GasRefillTrackingService {

    /**
     * 追踪一批 BROADCAST 补充交易。
     *
     * @return 本轮跃迁到终态的条数
     */
    int trackPendingBroadcasts();
}