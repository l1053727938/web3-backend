package com.ray.web3.scanner;

import com.ray.web3.service.SweepTrackingService;
import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 归集明细追踪器（第 6 周 Day 5-6）
 * <p>
 * Spring Scheduler + XXL-Job + Redisson 锁；只扫独立表 {@code sweep_item}，
 * 确认达标后推进 SUCCESS/FAILED 并重算批次状态。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "web3.sweep", name = "enabled", havingValue = "true")
public class SweepTracker {

    private static final String LOCK_KEY = "web3:sweep:track:lock";

    private final SweepTrackingService sweepTrackingService;
    private final RedissonClient redissonClient;

    @Scheduled(fixedDelayString = "${web3.sweep.track-interval-ms:60000}",
            initialDelayString = "${web3.sweep.track-interval-ms:60000}")
    public void trackByScheduler() {
        track("spring-scheduler");
    }

    @XxlJob("sweepTrackHandler")
    public void trackByXxlJob() {
        track("xxl-job");
    }

    private void track(String trigger) {
        RLock lock = redissonClient.getLock(LOCK_KEY);
        if (!lock.tryLock()) {
            log.debug("[{}] 其他实例正在追踪归集明细，跳过本轮", trigger);
            return;
        }
        try {
            int transitions = sweepTrackingService.trackPendingItems();
            if (transitions > 0) {
                log.info("[{}] 归集明细本轮跃迁 {} 笔至终态", trigger, transitions);
            }
        } catch (Exception e) {
            log.warn("[{}] 归集追踪失败（下一轮重试）: {}", trigger, e.getMessage());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}