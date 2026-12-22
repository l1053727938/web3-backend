package com.ray.web3.scanner;

import com.ray.web3.model.vo.SweepRunResult;
import com.ray.web3.service.SweepService;
import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 归集 Job（第 6 周 Day 5-6）
 * <p>
 * Spring Scheduler + XXL-Job 双通道；Redisson 锁保证多实例只跑一个。
 * 默认 1 小时；归集是低频批处理。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "web3.sweep", name = "enabled", havingValue = "true")
public class SweepJob {

    private static final String LOCK_KEY = "web3:sweep:run:lock";

    private final SweepService sweepService;
    private final RedissonClient redissonClient;

    @Scheduled(fixedDelayString = "${web3.sweep.interval-ms:3600000}",
            initialDelayString = "${web3.sweep.interval-ms:3600000}")
    public void runByScheduler() {
        runOnce("spring-scheduler");
    }

    @XxlJob("sweepHandler")
    public void runByXxlJob() {
        runOnce("xxl-job");
    }

    private void runOnce(String trigger) {
        RLock lock = redissonClient.getLock(LOCK_KEY);
        if (!lock.tryLock()) {
            log.debug("[{}] 其他实例正在归集，跳过本轮", trigger);
            return;
        }
        try {
            SweepRunResult result = sweepService.runOnce();
            if (!"NO_CANDIDATES".equals(result.outcome()) && !"DISABLED".equals(result.outcome())) {
                log.info("[{}] 归集 outcome={} batches={} items={} message={}",
                        trigger, result.outcome(), result.batchNos(), result.itemCount(), result.message());
            }
        } catch (Exception e) {
            log.error("[{}] 归集失败，下一轮重试: {}", trigger, e.getMessage(), e);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}