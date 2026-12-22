package com.ray.web3.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ray.web3.model.entity.SweepItem;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 归集明细 Mapper（第 6 周 Day 5-6）
 * <p>
 * 状态机：INIT（待发送/结果不确定）→ BROADCAST（已广播待确认）→ SUCCESS/FAILED。
 * INIT 带 raw_tx 时可原样重发。
 */
public interface SweepItemMapper extends BaseMapper<SweepItem> {

    @Select("""
            SELECT * FROM sweep_item
            WHERE batch_no = #{batchNo}
            ORDER BY id
            """)
    List<SweepItem> selectByBatchNo(@Param("batchNo") String batchNo);

    @Select("""
            SELECT * FROM sweep_item
            WHERE status = #{status}
            ORDER BY updated_at ASC
            LIMIT #{limit}
            """)
    List<SweepItem> selectByStatus(@Param("status") String status, @Param("limit") int limit);

    @Select("""
            SELECT * FROM sweep_item
            WHERE status = 'INIT' AND raw_tx IS NOT NULL
            ORDER BY id ASC
            LIMIT #{limit}
            """)
    List<SweepItem> selectInitWithRawTx(@Param("limit") int limit);

    @Select("""
            SELECT COUNT(*) FROM sweep_item
            WHERE status IN ('INIT', 'BROADCAST')
            """)
    int countInFlight();

    @Update("""
            UPDATE sweep_item
            SET tx_hash = #{txHash}, status = 'BROADCAST'
            WHERE id = #{id} AND status = 'INIT'
            """)
    int markBroadcast(@Param("id") Long id, @Param("txHash") String txHash);

    @Update("""
            UPDATE sweep_item
            SET status = 'SUCCESS', error_message = NULL
            WHERE id = #{id} AND status = 'BROADCAST'
            """)
    int markSuccess(@Param("id") Long id);

    @Update("""
            UPDATE sweep_item
            SET status = 'FAILED', error_message = #{errorMessage}
            WHERE id = #{id} AND status IN ('INIT', 'BROADCAST')
            """)
    int markFailed(@Param("id") Long id, @Param("errorMessage") String errorMessage);

    @Update("""
            UPDATE sweep_item
            SET updated_at = NOW()
            WHERE id = #{id} AND status = 'BROADCAST'
            """)
    int touchBroadcast(@Param("id") Long id);
}