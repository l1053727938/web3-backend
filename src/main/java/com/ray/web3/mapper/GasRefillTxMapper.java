package com.ray.web3.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ray.web3.model.entity.GasRefillTx;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * Gas 补充交易任务表 Mapper（第 6 周 Day 3-4）
 * <p>
 * 状态机：INIT（已落库，可能未广播/结果不确定）→ BROADCAST（已广播待确认）
 * → SUCCESS/FAILED。INIT 带 {@code raw_tx} 时可原样重发。
 * <p>
 * 严禁把本表 hash 写入 {@code withdraw_record.transaction_hash}：提币追踪会拿错误收据判 SUCCESS。
 */
public interface GasRefillTxMapper extends BaseMapper<GasRefillTx> {

    @Select("""
            SELECT * FROM gas_refill_tx WHERE refill_no = #{refillNo}
            """)
    GasRefillTx selectByRefillNo(@Param("refillNo") String refillNo);

    /** 按状态取一批（追踪用，按 updated_at 轮换防饿死） */
    @Select("""
            SELECT * FROM gas_refill_tx
            WHERE status = #{status}
            ORDER BY updated_at ASC
            LIMIT #{limit}
            """)
    List<GasRefillTx> selectByStatus(@Param("status") String status, @Param("limit") int limit);

    /** 取可重发的 INIT 记录（已签名裸交易存在） */
    @Select("""
            SELECT * FROM gas_refill_tx
            WHERE status = 'INIT' AND raw_tx IS NOT NULL
            ORDER BY id ASC
            LIMIT #{limit}
            """)
    List<GasRefillTx> selectInitWithRawTx(@Param("limit") int limit);

    /** 是否已有在途补充（INIT/BROADCAST）：有则本轮不再发新的，防重复补充 */
    @Select("""
            SELECT COUNT(*) FROM gas_refill_tx
            WHERE status IN ('INIT', 'BROADCAST')
            """)
    int countInFlight();

    /** 广播成功回填 hash；仅从 INIT 流转 */
    @Update("""
            UPDATE gas_refill_tx
            SET transaction_hash = #{txHash}, status = 'BROADCAST'
            WHERE refill_no = #{refillNo} AND status = 'INIT'
            """)
    int markBroadcast(@Param("refillNo") String refillNo, @Param("txHash") String txHash);

    /** 收据成功且确认数达标 → SUCCESS；仅从 BROADCAST 流转 */
    @Update("""
            UPDATE gas_refill_tx
            SET status = 'SUCCESS', error_message = NULL
            WHERE refill_no = #{refillNo} AND status = 'BROADCAST'
            """)
    int markSuccess(@Param("refillNo") String refillNo);

    /** 失败终态：INIT（节点拒绝）或 BROADCAST（上链 Revert）都允许 */
    @Update("""
            UPDATE gas_refill_tx
            SET status = 'FAILED', error_message = #{errorMessage}
            WHERE refill_no = #{refillNo} AND status IN ('INIT', 'BROADCAST')
            """)
    int markFailed(@Param("refillNo") String refillNo,
                   @Param("errorMessage") String errorMessage);

    /** 未出结果时推进 updated_at，防固定几笔占满批次队头 */
    @Update("""
            UPDATE gas_refill_tx
            SET updated_at = NOW()
            WHERE refill_no = #{refillNo} AND status = 'BROADCAST'
            """)
    int touchBroadcast(@Param("refillNo") String refillNo);
}