package com.ray.web3.service;

/**
 * 提币失败/撤销补偿（第 4 周 Day 3-4，第 5 周扩展 REPLACED）
 * <p>
 * 处理 {@code withdraw_record.status IN ('FAILED','REPLACED') AND refund_status='NONE'} 的记录：
 * 按账本原冻结分录反查账户与金额，自动解冻，并把 {@code refund_status} 置 REFUNDED。
 * <p>
 * 与“通知失败”无关：{@code outbox_message.status=FAILED} / {@code deposit_record.notify_status=FAILED}
 * 是消息投递失败，不会触发资金补偿；本服务只认提币业务终态。
 */
public interface WithdrawRefundService {

    /**
     * 扫描并补偿一批终态提币（FAILED / REPLACED）
     *
     * @return 本轮成功处理（含“无需解冻”）的条数
     */
    int refundTerminalWithdrawals();
}
