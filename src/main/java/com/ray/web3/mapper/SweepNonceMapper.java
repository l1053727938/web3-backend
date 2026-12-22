package com.ray.web3.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ray.web3.model.entity.SweepNonce;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigInteger;

/**
 * 归集来源地址 Nonce 游标（第 6 周 Day 5-6）
 * <p>
 * 与提币 {@code wallet_nonce}、补充 {@code gas_refill_nonce} 完全隔离。
 */
public interface SweepNonceMapper extends BaseMapper<SweepNonce> {

    @Select("""
            SELECT next_nonce FROM sweep_nonce
            WHERE chain_id = #{chainId} AND address = #{address}
            FOR UPDATE
            """)
    BigInteger selectForUpdate(@Param("chainId") Long chainId, @Param("address") String address);

    @Select("""
            SELECT next_nonce FROM sweep_nonce
            WHERE chain_id = #{chainId} AND address = #{address}
            """)
    BigInteger selectCurrent(@Param("chainId") Long chainId, @Param("address") String address);

    @Insert("""
            INSERT IGNORE INTO sweep_nonce (chain_id, address, next_nonce)
            VALUES (#{chainId}, #{address}, #{initNonce})
            """)
    int insertIgnore(@Param("chainId") Long chainId, @Param("address") String address,
                     @Param("initNonce") BigInteger initNonce);

    @Update("""
            UPDATE sweep_nonce SET next_nonce = #{target}
            WHERE chain_id = #{chainId} AND address = #{address}
            """)
    int updateNext(@Param("chainId") Long chainId, @Param("address") String address,
                   @Param("target") BigInteger target);
}