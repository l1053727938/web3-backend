package com.ray.web3.model.vo;

import java.util.List;

/**
 * 归集执行结果（第 6 周 Day 5-6）
 *
 * @param outcome   DISABLED / CONFIG_ERROR / IN_FLIGHT / NO_CANDIDATES / SENT
 * @param batchNos  本轮创建的批次号
 * @param itemCount 本轮明细数
 * @param message   说明
 */
public record SweepRunResult(String outcome, List<String> batchNos, int itemCount, String message) {
}