package com.ray.web3.scanner;

import com.ray.web3.service.WithdrawSettlementService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 提币成功结算扫描器（第 5 周：提币冻结链路）
 * <p>
 * 周期驱动 {@link WithdrawSettlementService}，把 SUCCESS 且未结算的提币扣减冻结、
 * 恢复平台代收负债。不加分布式锁：结算幂等（settle_status 条件更新 + 账本 uk_biz）。
 * <p>
 * 异常只记录不抛出，避免一次账本抖动中断调度线程。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "web3.withdraw", name = "enabled", havingValue = "true")
public class WithdrawSettlementScanner {

    private final WithdrawSettlementService withdrawSettlementService;

    @Scheduled(fixedDelayString = "${web3.withdraw.settle-scan-interval-ms:60000}",
            initialDelayString = "${web3.withdraw.settle-scan-interval-ms:60000}")
    public void scan() {
        try {
            int settled = withdrawSettlementService.settleSucceededWithdrawals();
            if (settled > 0) {
                log.info("[withdraw-settle] 定时结算完成 {} 笔", settled);
            }
        } catch (Exception e) {
            log.error("[withdraw-settle] 扫描异常，下一轮重试: {}", e.getMessage(), e);
        }
    }
}