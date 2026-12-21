package com.ray.web3.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigInteger;
import java.time.LocalDateTime;

/**
 * Gas 补充账户 Nonce 游标（第 6 周 Day 3-4）
 * <p>
 * 每 (chain_id, address) 一行，next_nonce = 该补充账户下一个待分配 Nonce。
 * 与提币的 {@code wallet_nonce} 完全隔离：补充交易和提币各用各的计数器。
 */
@Data
@TableName("gas_refill_nonce")
public class GasRefillNonce {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 链 ID */
    private Long chainId;

    /** 补充账户地址（小写），即交易发送方 */
    private String address;

    /** 下一个待分配的 Nonce（分配即推进） */
    private BigInteger nextNonce;

    private LocalDateTime updatedAt;

    private LocalDateTime createdAt;
}