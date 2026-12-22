package com.ray.web3.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ray.web3.model.entity.SweepBatch;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 归集批次 Mapper（第 6 周 Day 5-6）
 */
public interface SweepBatchMapper extends BaseMapper<SweepBatch> {

    @Select("""
            SELECT * FROM sweep_batch WHERE batch_no = #{batchNo}
            """)
    SweepBatch selectByBatchNo(@Param("batchNo") String batchNo);

    @Select("""
            SELECT * FROM sweep_batch
            ORDER BY id DESC
            LIMIT #{limit}
            """)
    List<SweepBatch> selectRecent(@Param("limit") int limit);

    /** 状态回写：SENT/SUCCESS/PARTIAL/FAILED */
    @Update("""
            UPDATE sweep_batch
            SET status = #{status}, error_message = #{errorMessage}
            WHERE batch_no = #{batchNo}
            """)
    int updateStatus(@Param("batchNo") String batchNo,
                     @Param("status") String status,
                     @Param("errorMessage") String errorMessage);
}