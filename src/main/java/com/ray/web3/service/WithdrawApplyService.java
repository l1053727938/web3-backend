package com.ray.web3.service;

import com.ray.web3.model.entity.WithdrawRecord;

import java.math.BigInteger;

/**
 * 用户提币申请编排（第 5 周：提币冻结链路；第 7 周 Day 1-2：三件事分离 + 手续费分录）
 * <p>
 * 与 {@link Erc20WithdrawService} 的分工：本服务负责“用户资产语义”——解析账户、
 * 冻结可用余额、扣手续费、把冻结与链上广播串起来；链上执行仍由 {@code Erc20WithdrawService} 完成。
 * <p>
 * 三个数字必须分开（例：用户提 100 USDT、手续费 1 USDT、链上实际转 99 USDT）：
 * <ul>
 *   <li>申请总额 {@code rawValue}：用户视角要提的金额（100）；</li>
 *   <li>手续费 {@code feeRaw}：平台收取的手续费（1，可选、默认 0）；</li>
 *   <li>链上净额 {@code netRaw = rawValue - feeRaw}：真正落 {@code withdraw_record.raw_value}
 *       并广播的金额（99）。</li>
 * </ul>
 * 顺序固定：校验 → 落 INIT（净额 + fee）→ 账本冻结净额 → 扣手续费（{@code FEE} 分录，与本金分录不同
 * biz_type）→ 签名广播。冻结失败会标记 FAILED 且不广播；手续费扣减失败会解冻净额并放弃记录；
 * 广播后失败/撤销由退款扫描器解冻净额并冲正手续费。广播结果不确定时保持 INIT，由 INIT 接管与退款扫描器
 * 按状态机收敛。
 */
public interface WithdrawApplyService {

    /**
     * 发起一笔带用户资产冻结的提币（无手续费，兼容第 5 周调用方）。
     *
     * @param userId        用户 ID
     * @param tokenContract 代币合约地址
     * @param recipient     提币目标地址
     * @param rawValue      金额（代币最小单位；无手续费时即链上净额）
     * @param currency      币种符号
     * @return 提币记录（成功广播时 status=BROADCAST）
     */
    WithdrawRecord apply(long userId, String tokenContract, String recipient,
                         BigInteger rawValue, String currency);

    /**
     * 发起一笔带手续费的用户提币（第 7 周 Day 1-2）。
     *
     * @param userId        用户 ID
     * @param tokenContract 代币合约地址
     * @param recipient     提币目标地址
     * @param rawValue      申请总额（用户视角要提的金额，代币最小单位）
     * @param feeRaw        手续费（代币最小单位；null/0 表示不收手续费；必须 0 ≤ feeRaw &lt; rawValue）
     * @param currency      币种符号
     * @return 提币记录（raw_value = rawValue - feeRaw，fee = 手续费展示额，成功广播时 status=BROADCAST）
     * @throws IllegalArgumentException 参数/币种/金额/手续费非法，或用户可用余额不足（账本冻结/扣费失败）
     * @throws IllegalStateException    链上执行失败或广播结果不确定（记录保留 INIT）
     */
    WithdrawRecord apply(long userId, String tokenContract, String recipient,
                         BigInteger rawValue, BigInteger feeRaw, String currency);
}
