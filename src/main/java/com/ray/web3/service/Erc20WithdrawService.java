package com.ray.web3.service;

import com.ray.web3.model.entity.WithdrawRecord;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * ERC-20 提币交易服务（第 3 周：写与发交易，CEX 提币网关雏形）
 * <p>
 * 本周打通执行层四步：构造 calldata → Gas 估算 → Nonce 分配 → 本地签名 + 广播；
 * 广播后的确认追踪属于 Day 3-4，卡单加速与撤销覆盖属于 Day 5-7（本接口 {@code accelerate}/{@code cancel}）。
 * <p>
 * 第 5 周补充：业务编排层把流程拆成 {@link #prepareWithdraw}（落 INIT）→ 账本冻结 →
 * {@link #broadcastPrepared}（签名广播），冻结失败时用 {@link #abortPrepared} 回滚状态；
 * 原 {@link #submitWithdraw} 保持“准备 + 广播”的组合语义，供低层/运维调用。
 * 风控/审核仍在第 8 周。
 */
public interface Erc20WithdrawService {

    /**
     * 发起一笔热钱包 ERC-20 提币（同步执行到"已广播"，返回落库记录供后续追踪）
     * <p>
     * <b>不冻结用户资产</b>：这是低层执行入口；面向用户的提币申请请调用
     * {@code WithdrawApplyService.apply}（落 INIT → 账本冻结 → 广播）。
     *
     * @param tokenContract 代币合约地址（0x 前缀，大小写不限、内部归一小写）
     * @param recipient     提币目标地址
     * @param rawValue      提币金额（代币最小单位，uint256）
     * @return 提币记录（status=BROADCAST 含 txHash；失败路径抛异常且记录已落 FAILED/保留 INIT 锚点）
     * @throws IllegalStateException 校验失败 / 估算 Revert / 广播被确定性拒绝 / 广播结果不确定（超时）
     */
    WithdrawRecord submitWithdraw(String tokenContract, String recipient, BigInteger rawValue);

    /**
     * 准备阶段：Gas 估算 + Nonce 分配 + 落库 INIT，不签名不广播（无手续费，兼容旧调用方）。
     * <p>
     * 返回记录里的 {@code withdrawNo} 供上层做账本冻结；失败时不会留下可广播的记录
     * （insert 失败会回拨 Nonce 后抛出）。
     */
    WithdrawRecord prepareWithdraw(String tokenContract, String recipient, BigInteger rawValue);

    /**
     * 准备阶段（第 7 周 Day 1-2）：{@code rawValue} 为链上实际转出的净额，{@code fee} 为用户手续费
     * （代币展示精度，仅落库 {@code withdraw_record.fee} 供展示/对账；链下手续费分录由
     * {@code LedgerService.chargeWithdrawFee} 单独记）。
     *
     * @param rawValue 链上实际转出净额（申请总额 - fee，代币最小单位）
     * @param fee      手续费（代币展示精度；null 视为 0，不能为负）
     */
    WithdrawRecord prepareWithdraw(String tokenContract, String recipient,
                                   BigInteger rawValue, BigDecimal fee);

    /**
     * 广播阶段：按已落库记录的字段重建 calldata、本地签名并广播。
     * <p>
     * 签名失败（交易必然未发出）会标记 FAILED 并回拨 Nonce；广播网络异常保持 INIT，
     * 节点明确拒绝标记 FAILED，成功则回填 txHash 转 BROADCAST。
     */
    WithdrawRecord broadcastPrepared(WithdrawRecord record);

    /**
     * 放弃一笔尚未广播的 INIT 记录（如账本冻结失败）：标记 FAILED 并回拨 Nonce。
     * <p>
     * 只允许在从未调用 {@link #broadcastPrepared} 时使用，否则可能把已上链的交易误标失败。
     */
    void abortPrepared(WithdrawRecord record, String reason);

    /**
     * 按提币单号查询记录（供调用方轮询状态 / 对账）
     *
     * @param withdrawNo 提交时返回的单号（WD 前缀）
     * @return 落库记录（含当前 status：INIT/BROADCAST/FAILED）
     * @throws IllegalArgumentException 单号不存在
     */
    WithdrawRecord queryWithdraw(String withdrawNo);

    /**
     * 加速一笔已卡单的提币（Day 5-7 Replace-by-fee）：拿本行已占的 Nonce 与原始转账字段，
     * <b>只把 gas 单价提上去重新签名广播</b>，让内存池里那笔便宜交易被自己替掉
     * <p>
     * 之所以能安全重播：接收地址与金额与原交易逐字节一致，同 Nonce 决定了这两笔只能活一笔，
     * 不存在“加速一次 = 多提一次币”。加速失败一律不改库也不回拨 Nonce：
     * 该 Nonce 早已被本行提币占用，回拨等于把它再分配给别人 = 双花
     *
     * @param withdrawNo 待加速的提币单号（必须处于 BROADCAST）
     * @return 回填后的最新记录（status 仍为 BROADCAST，txHash/gasPrice 已换成新交易）
     * @throws IllegalArgumentException 单号不存在
     * @throws IllegalStateException    状态非 BROADCAST / 非本热钱包交易 / 候选价超封顶 / 被节点拒绝 / 广播结果不确定
     */
    WithdrawRecord accelerateWithdraw(String withdrawNo);

    /**
     * 撤销一笔已卡单的提币（Day 5-7）：用同一 Nonce 广播一笔“自己转给自己”的 0 值空交易把原交易顶掉，
     * 原单转 {@code REPLACED} 作废（本笔提币再不可能上链执行）
     * <p>
     * 空交易哈希只写进 {@code error_message}、不覆盖 {@code transaction_hash}，否则追踪会拿它的
     * 成功收据把这笔提币误写成 SUCCESS。撤销不归还 Nonce：该 Nonce 由空交易正常消耗，链上口径本就前进
     * <p>
     * ⚠ 本方法只完成链上动作，<b>不做退款/解冻</b>——那属于账务侧业务编排（第 8 周）
     *
     * @param withdrawNo 待撤销的提币单号（必须处于 BROADCAST）
     * @return 回填后的最新记录（status=REPLACED）
     * @throws IllegalArgumentException 单号不存在
     * @throws IllegalStateException    状态非 BROADCAST / 非本热钱包交易 / 被节点拒绝 / 广播结果不确定
     */
    WithdrawRecord cancelWithdraw(String withdrawNo);
}
