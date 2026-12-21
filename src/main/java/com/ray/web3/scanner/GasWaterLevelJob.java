package com.ray.web3.scanner;

import com.ray.web3.model.vo.GasRefillResult;
import com.ray.web3.service.GasRefillService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.xxl.job.core.handler.annotation.XxlJob;

/**
 * Gas 水位 Job（第 6 周 Day 3-4）
 * <p>
 * 每 5 分钟触发 {@link GasRefillService#runOnce()}：热钱包低于阈值时从归集账户补 ETH。
 * 与 {@link AutoBackfillScanner} 同款双通道：Spring Scheduler + XXL-Job；
 * 多实例用 Redisson 锁只让一个节点执行。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "web3.gas.refill", name = "enabled", havingValue = "true")
public class GasWaterLevelJob {

    private static final String LOCK_KEY = "web3:gas:refill:lock";

    private final GasRefillService gasRefillService;
    private final RedissonClient redissonClient;

    @Scheduled(fixedDelayString = "${web3.gas.refill.interval-ms:300000}",
            initialDelayString = "${web3.gas.refill.interval-ms:300000}")
    public void runByScheduler() {
        runOnce("spring-scheduler");
    }

    @XxlJob("gasWaterLevelHandler")
    public void runByXxlJob() {
        runOnce("xxl-job");
    }

    private void runOnce(String trigger) {
        RLock lock = redissonClient.getLock(LOCK_KEY);
        if (!lock.tryLock()) {
            log.debug("[{}] 其他实例正在执行 Gas 水位检查，跳过本轮", trigger);
            return;
        }
        try {
            GasRefillResult result = gasRefillService.runOnce();
            if (!"NO_DEFICIT".equals(result.outcome()) && !"DISABLED".equals(result.outcome())) {
                log.info("[{}] Gas 水位检查 outcome={} refillNo={} amountWei={} deficitWei={} message={}",
                        trigger, result.outcome(), result.refillNo(), result.amountWei(),
                        result.deficitWei(), result.message());
            }
        } catch (Exception e) {
            log.error("[{}] Gas 水位检查失败，下一轮重试: {}", trigger, e.getMessage(), e);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}