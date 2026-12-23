package com.ray.web3.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ray.web3.model.entity.WithdrawRecord;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 提币记录 Mapper（第 3 周：写与发交易）
 * <p>
 * 写入走 {@code BaseMapper#insert}（INIT 落库）与 {@code BaseMapper#updateById}（状态回填）；
 * 这里只补按业务键的读写：单号回读 + 广播结果回填 + Day 3-4 确认追踪的状态扫描与终态回填
 * + Day 5-7 卡单扫描与加速/替换回填
 */
public interface WithdrawRecordMapper extends BaseMapper<WithdrawRecord> {

    /**
     * 按提币单号回读（幂等查询：用户重复提交相同单号直接返回已有结果，不再铸造新交易）
     */
    @Select("""
            SELECT * FROM withdraw_record WHERE withdraw_no = #{withdrawNo}
            """)
    WithdrawRecord selectByWithdrawNo(@Param("withdrawNo") String withdrawNo);

    /**
     * 广播成功后回填交易哈希并推进状态；仅从 INIT 流转，重复回填返回 0 行防串改
     */
    @Update("""
            UPDATE withdraw_record
            SET transaction_hash = #{transactionHash}, status = #{status}
            WHERE withdraw_no = #{withdrawNo} AND status = 'INIT'
            """)
    int markBroadcast(@Param("withdrawNo") String withdrawNo,
                      @Param("transactionHash") String transactionHash,
                      @Param("status") String status);

    /**
     * 失败落状态并记录原因（估算 revert、节点拒接等），nonce/gas 保留供排查
     */
    @Update("""
            UPDATE withdraw_record
            SET status = 'FAILED', error_message = #{errorMessage}
            WHERE withdraw_no = #{withdrawNo} AND status = 'INIT'
            """)
    int markFailed(@Param("withdrawNo") String withdrawNo,
                   @Param("errorMessage") String errorMessage);

    /**
     * 按状态取一批待追踪记录（Day 3-4 确认追踪扫描入口）：命中 {@code idx_status (status, updated_at)}，
     * 按 {@code updated_at} 升序优先处理广播最久的一笔，limit 限单轮批量防 RPC 配额被一次打爆
     * <p>
     * ⚠ 本排序隐含一个活性约定：未跃迁的记录必须由追踪方调 {@link #touchBroadcast} 回写
     * {@code updated_at}，否则卡单因状态不变、时间戳不前进而永久霸占队头，满 limit 后会把新交易的
     * 确认推进完全饿死（心跳不是可选优化，而是本查询能持续正常工作的前提）
     */
    @Select("""
            SELECT * FROM withdraw_record
            WHERE status = #{status}
            ORDER BY updated_at ASC
            LIMIT #{limit}
            """)
    List<WithdrawRecord> selectByStatus(@Param("status") String status, @Param("limit") int limit);

    /**
     * 确认达标回填 SUCCESS；仅从 BROADCAST 流转，重复回填返回 0 行（并发追踪/重跑天然幂等）。
     * 同时清 {@code error_message}：该字段可能存有追踪中途写的"卡单待处理"临时备注，
     * 交易既然已确认达标，留着它会误导排查（真正的失败原因走 {@link #markReverted} 覆写）
     */
    @Update("""
            UPDATE withdraw_record
            SET status = 'SUCCESS', error_message = NULL
            WHERE withdraw_no = #{withdrawNo} AND status = 'BROADCAST'
            """)
    int markSuccess(@Param("withdrawNo") String withdrawNo);

    /**
     * 上链后 Revert（receipt.status=0x0）回填 FAILED：与 {@link #markFailed} 的区别在起点状态是 BROADCAST
     * （已成功广播、只是执行失败），error_message 记录收据里的 revertReason
     */
    @Update("""
            UPDATE withdraw_record
            SET status = 'FAILED', error_message = #{errorMessage}
            WHERE withdraw_no = #{withdrawNo} AND status = 'BROADCAST'
            """)
    int markReverted(@Param("withdrawNo") String withdrawNo,
                     @Param("errorMessage") String errorMessage);

    /**
     * INIT 接管：链上已确认本笔执行成功 → 回填 SUCCESS（第 5 周 Day 5-6）。
     * <p>
     * 仅从 INIT 流转，重复执行返回 0 行；不回拨 nonce。
     */
    @Update("""
            UPDATE withdraw_record
            SET status = 'SUCCESS', transaction_hash = #{txHash}, error_message = NULL
            WHERE withdraw_no = #{withdrawNo} AND status = 'INIT'
            """)
    int markInitSuccess(@Param("withdrawNo") String withdrawNo, @Param("txHash") String txHash);

    /**
     * INIT 接管：确定失败（上链 Revert 或同 nonce 被顶替）→ FAILED。
     * <p>
     * 解冻由 {@code WithdrawRefundScanner} 异步完成；本方法只改状态，不回拨 nonce。
     */
    @Update("""
            UPDATE withdraw_record
            SET status = 'FAILED',
                transaction_hash = COALESCE(#{txHash}, transaction_hash),
                error_message = #{errorMessage}
            WHERE withdraw_no = #{withdrawNo} AND status = 'INIT'
            """)
    int markInitFailed(@Param("withdrawNo") String withdrawNo,
                       @Param("txHash") String txHash,
                       @Param("errorMessage") String errorMessage);

    /** INIT 未判定时推进 updated_at，避免队头固定占满批次（与 BROADCAST 心跳同口径） */
    @Update("""
            UPDATE withdraw_record
            SET updated_at = NOW()
            WHERE withdraw_no = #{withdrawNo} AND status = 'INIT'
            """)
    int touchInit(@Param("withdrawNo") String withdrawNo);

    /**
     * 取待解冻补偿的终态记录（第 4 周 Day 3-4；第 5 周扩展 REPLACED）：
     * {@code FAILED}（节点拒绝/Revert）与 {@code REPLACED}（撤销覆盖）都不会再上链执行，
     * 都要释放冻结；只处理 {@code refund_status='NONE'}，补偿成功后置 REFUNDED。
     */
    @Select("""
            SELECT * FROM withdraw_record
            WHERE status IN ('FAILED', 'REPLACED') AND refund_status = 'NONE'
            ORDER BY id
            LIMIT #{limit}
            """)
    List<WithdrawRecord> selectUnrefundedTerminal(@Param("limit") int limit);

    /**
     * 标记解冻补偿已完成：即使原冻结分录不存在（无需解冻）也置位，防止反复扫描。
     * 同样覆盖 FAILED / REPLACED，并用 refund_status 条件更新防并发重复置位。
     */
    @Update("""
            UPDATE withdraw_record
            SET refund_status = 'REFUNDED'
            WHERE withdraw_no = #{withdrawNo}
              AND status IN ('FAILED', 'REPLACED')
              AND refund_status = 'NONE'
            """)
    int markRefunded(@Param("withdrawNo") String withdrawNo);

    /**
     * 取待结算的 SUCCESS 记录：用户冻结余额需要扣减，平台代收负债恢复。
     * 结算成功（或历史无冻结分录）后置 SETTLED，避免每轮重复扫描。
     */
    @Select("""
            SELECT * FROM withdraw_record
            WHERE status = 'SUCCESS' AND settle_status = 'NONE'
            ORDER BY id
            LIMIT #{limit}
            """)
    List<WithdrawRecord> selectSucceededUnsettled(@Param("limit") int limit);

    /** 标记成功结算完成；条件更新防并发重复置位 */
    @Update("""
            UPDATE withdraw_record
            SET settle_status = 'SETTLED'
            WHERE withdraw_no = #{withdrawNo}
              AND status = 'SUCCESS'
              AND settle_status = 'NONE'
            """)
    int markSettled(@Param("withdrawNo") String withdrawNo);

    /**
     * 回填链上真实 gas 成本（第 7 周 Day 1-2）：{@code gasUsed × effectiveGasPrice} 换算成 ETH 展示精度。
     * <p>
     * 只在记录已是 SUCCESS 或链上 Revert 确认的 FAILED 后由追踪侧调用；与手续费 {@code fee} 分列，
     * 一个是平台真实支出，一个是平台向用户收的收入（Revert 同样消耗 gas，只要拿到收据就应记账）。
     */
    @Update("""
            UPDATE withdraw_record
            SET gas_cost = #{gasCost}
            WHERE withdraw_no = #{withdrawNo} AND status IN ('SUCCESS', 'FAILED')
            """)
    int updateGasCost(@Param("withdrawNo") String withdrawNo, @Param("gasCost") BigDecimal gasCost);

    /**
     * 追踪心跳：本轮未得出终态的 BROADCAST 记录回写 {@code updated_at} 使其排到队尾。
     * <p>
     * 只动时间戳不动 status，因此不穿越状态机；作用是给 {@link #selectByStatus} 的 {@code updated_at ASC}
     * 提供轮转公平，防卡单固定占据队头把批次名额吃光。代价是 {@code updated_at} 从"最后状态变更时间"
     * 变为"最后观察时间"，记录年龄一律改用 {@code created_at} 计算，不得再拿 {@code updated_at} 推算
     */
    @Update("""
            UPDATE withdraw_record
            SET updated_at = NOW()
            WHERE withdraw_no = #{withdrawNo} AND status = 'BROADCAST'
            """)
    int touchBroadcast(@Param("withdrawNo") String withdrawNo);

    /**
     * 卡单首次标注：仅写 {@code error_message}（附诊断结果），<b>不改 status</b>——结果仍不确定时不能落终态。
     * <p>
     * {@code AND error_message IS NULL} 保证每笔只标注一次，不会被每轮心跳重复写库；
     * 加速成功后 {@link #markAccelerated} 会清空它，使本笔能重新接受下一轮标注；
     * 自动加速（Day 5-7）达次数上限、或提价超封顶时也复用本方法留单给人工
     */
    @Update("""
            UPDATE withdraw_record
            SET error_message = #{errorMessage}
            WHERE withdraw_no = #{withdrawNo} AND status = 'BROADCAST' AND error_message IS NULL
            """)
    int markStuck(@Param("withdrawNo") String withdrawNo,
                  @Param("errorMessage") String errorMessage);

    /**
     * 取一批已卡单的 {@code BROADCAST} 记录（Day 5-7 自动加速扫描入口）：比 {@link #selectByStatus}
     * 多一道 {@code created_at <} 门槛，只拾年龄超阈的真卡单，不把刚广播、正常排队交易拉去提价
     * <p>
     * 阈值由应用侧算好后传入（不依赖 {@code DATE_SUB(NOW())} 的参数化写法）：{@code created_at} 是 DB 时钟、
     * 入参是应用时钟，两者偏差远小于卡单阈值的量级（分钟级），不会因此误判；年龄一律用 {@code created_at}
     * 而非已被心跳占用的 {@code updated_at}，但排序仍用 {@code updated_at} 以保持批次轮转公平
     */
    @Select("""
            SELECT * FROM withdraw_record
            WHERE status = #{status} AND created_at < #{createdBefore}
            ORDER BY updated_at ASC
            LIMIT #{limit}
            """)
    List<WithdrawRecord> selectStuck(@Param("status") String status,
                                    @Param("createdBefore") LocalDateTime createdBefore,
                                    @Param("limit") int limit);

    /**
     * 加速重播成功后的原地回填（Day 5-7 RBF）：同 Nonce 新交易替掉内存池里的旧交易，因
     * {@code uk_chain_wallet_nonce} 唯一键不能另插一行，所以是换 {@code transaction_hash}/{@code gas_price}
     * 并计一次 {@code accelerate_count}，状态仍留 BROADCAST（新交易同样待确认）
     * <p>
     * 同时清 {@code error_message}：旧卡单标注已对新交易失效，留着会挡住下一轮 {@link #markStuck}
     * 重新标注（它带 {@code error_message IS NULL} 条件），也会误导排查
     */
    @Update("""
            UPDATE withdraw_record
            SET transaction_hash = #{transactionHash}, gas_price = #{gasPrice},
                accelerate_count = accelerate_count + 1, error_message = NULL
            WHERE withdraw_no = #{withdrawNo} AND status = 'BROADCAST'
            """)
    int markAccelerated(@Param("withdrawNo") String withdrawNo,
                        @Param("transactionHash") String transactionHash,
                        @Param("gasPrice") BigInteger gasPrice);

    /**
     * 本笔提币交易作废转 REPLACED（Day 5-7）：用于“同 Nonce 已被另一笔交易消耗”——无论是节点外
     * 替换、还是本系统主动发撤销空交易覆盖，本笔都再不可能上链执行
     * <p>
     * 刻意<b>不改</b> {@code transaction_hash}：该字段始终代指“本行原提币交易”；替换者/撤销者的哈希
     * 写进 {@code error_message} 文本。若把空交易哈希覆盖上来，追踪会拿它的成功收据把提币误写成 SUCCESS
     */
    @Update("""
            UPDATE withdraw_record
            SET status = 'REPLACED', error_message = #{errorMessage}
            WHERE withdraw_no = #{withdrawNo} AND status = 'BROADCAST'
            """)
    int markReplaced(@Param("withdrawNo") String withdrawNo,
                     @Param("errorMessage") String errorMessage);
}
