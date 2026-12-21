package com.ray.web3.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ray.web3.model.entity.GasRefillNonce;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigInteger;

/**
 * 补充账户 Nonce 分配游标（第 6 周 Day 3-4）
 * <p>
 * 与 {@link WalletNonceMapper}（提币热钱包）完全独立：补充交易和提币各用各的计数器，
 * 避免两边互抢 Nonce 导致都卡住。
 */
public interface GasRefillNonceMapper extends BaseMapper<GasRefillNonce> {

    /** 事务内行锁读取当前待分配 Nonce；不存在返回 null（服务层先初始化再重取） */
    @Select("""
            SELECT next_nonce FROM gas_refill_nonce
            WHERE chain_id = #{chainId} AND address = #{address}
            FOR UPDATE
            """)
    BigInteger selectForUpdate(@Param("chainId") Long chainId, @Param("address") String address);

    /** 无锁读（观测/种子判断用，不用于分配路径） */
    @Select("""
            SELECT next_nonce FROM gas_refill_nonce
            WHERE chain_id = #{chainId} AND address = #{address}
            """)
    BigInteger selectCurrent(@Param("chainId") Long chainId, @Param("address") String address);

    /** 幂等初始化游标：INSERT IGNORE 命中唯一键时静默跳过 */
    @Insert("""
            INSERT IGNORE INTO gas_refill_nonce (chain_id, address, next_nonce)
            VALUES (#{chainId}, #{address}, #{initNonce})
            """)
    int insertIgnore(@Param("chainId") Long chainId, @Param("address") String address,
                     @Param("initNonce") BigInteger initNonce);

    /** 推进/校准游标到目标值（分配路径在行锁事务内调用） */
    @Update("""
            UPDATE gas_refill_nonce SET next_nonce = #{target}
            WHERE chain_id = #{chainId} AND address = #{address}
            """)
    int updateNext(@Param("chainId") Long chainId, @Param("address") String address,
                   @Param("target") BigInteger target);
}