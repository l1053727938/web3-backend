package com.ray.web3.scanner;

import com.ray.web3.service.GasRefillTrackingService;
import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Gas 补充交易追踪器（第 6 周 Day 3-4）
 * <p>
 * 与 {@link WithdrawStatusTracker} 同款双通道（Spring Scheduler + XXL-Job + Redisson 锁），
 * 但操作独立任务表 {@code gas_refill_tx}：按 txHash 轮询收据，确认达标后 SUCCESS/FAILED。
 * 绝不触碰 {@code withdraw_record}。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "web3.gas.refill", name = "enabled", havingValue = "true")
public class GasRefillTracker {

    private static final String LOCK_KEY = "web3:gas:refill:track:lock";

    private final GasRefillTrackingService gasRefillTrackingService;
    private final RedissonClient redissonClient;

    @Scheduled(fixedDelayString = "${web3.gas.refill.track-interval-ms:60000}",
            initialDelayString = "${web3.gas.refill.track-interval-ms:60000}")
    public void trackByScheduler() {
        track("spring-scheduler");
    }

    @XxlJob("gasRefillTrackHandler")
    public void trackByXxlJob() {
        track("xxl-job");
    }

    private void track(String trigger) {
        RLock lock = redissonClient.getLock(LOCK_KEY);
        if (!lock.tryLock()) {
            log.debug("[{}] 其他实例正在追踪 Gas 补充交易，跳过本轮", trigger);
            return;
        }
        try {
            int transitions = gasRefillTrackingService.trackPendingBroadcasts();
            if (transitions > 0) {
                log.info("[{}] Gas 补充交易本轮跃迁 {} 笔至终态", trigger, transitions);
            }
        } catch (Exception e) {
            log.warn("[{}] Gas 补充交易追踪失败（下一轮重试）: {}", trigger, e.getMessage());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}