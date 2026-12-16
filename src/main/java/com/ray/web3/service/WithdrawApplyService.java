package com.ray.web3.service;

import com.ray.web3.model.entity.WithdrawRecord;

import java.math.BigInteger;

/**
 * 用户提币申请编排（第 5 周：提币冻结链路）
 * <p>
 * 与 {@link Erc20WithdrawService} 的分工：本服务负责“用户资产语义”——解析账户、
 * 冻结可用余额、把冻结与链上广播串起来；链上执行仍由 {@code Erc20WithdrawService} 完成。
 * <p>
 * 顺序固定：<b>落 INIT → 账本冻结 → 签名广播</b>。
 * 冻结失败会标记 FAILED 且不广播；广播结果不确定时保持 INIT，由 INIT 接管与退款扫描器
 * 按状态机收敛。
 */
public interface WithdrawApplyService {

    /**
     * 发起一笔带用户资产冻结的提币。
     *
     * @param userId        用户 ID
     * @param tokenContract 代币合约地址
     * @param recipient     提币目标地址
     * @param rawValue      金额（代币最小单位）
     * @param currency      币种符号
     * @return 提币记录（成功广播时 status=BROADCAST）
     * @throws IllegalArgumentException 参数/币种/金额非法，或用户可用余额不足（账本冻结失败）
     * @throws IllegalStateException    链上执行失败或广播结果不确定（记录保留 INIT）
     */
    WithdrawRecord apply(long userId, String tokenContract, String recipient,
                         BigInteger rawValue, String currency);
}