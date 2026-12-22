package com.ray.web3.service;

/**
 * 归集明细追踪（第 6 周 Day 5-6）
 * <p>
 * 扫 {@code sweep_item.status='BROADCAST'}，按收据/确认数推进 SUCCESS/FAILED，
 * 并重算所属批次状态。
 */
public interface SweepTrackingService {

    /**
     * 追踪一批 BROADCAST 明细。
     *
     * @return 本轮跃迁到终态的明细数
     */
    int trackPendingItems();
}