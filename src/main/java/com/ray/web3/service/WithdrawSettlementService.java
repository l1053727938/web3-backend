package com.ray.web3.service;

/**
 * 提币成功结算（第 5 周：提币冻结链路）
 * <p>
 * 只处理 {@code withdraw_record.status='SUCCESS' AND settle_status='NONE'} 的记录：
 * 按账本原冻结分录反查账户与金额，扣减用户 {@code FROZEN}、恢复平台代收负债，
 * 并把 {@code settle_status} 置 SETTLED。
 * <p>
 * 与退款服务对称：SUCCESS 结算、FAILED/REPLACED 解冻；两者都先调账本、成功后才回写状态，
 * 账本失败保持 NONE 等下一轮重试。
 */
public interface WithdrawSettlementService {

    /**
     * 扫描并结算一批成功提币
     *
     * @return 本轮成功处理（含“无冻结分录无需结算”）的条数
     */
    int settleSucceededWithdrawals();
}