package com.ray.web3.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigInteger;
import java.time.LocalDateTime;

/**
 * 归集来源地址 Nonce 游标（第 6 周 Day 5-6）
 * <p>
 * 每个用户充值地址各自一行，与提币/补充 nonce 表完全隔离。
 */
@Data
@TableName("sweep_nonce")
public class SweepNonce {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long chainId;

    /** 归集来源地址（小写） */
    private String address;

    /** 下一个待分配 Nonce */
    private BigInteger nextNonce;

    private LocalDateTime updatedAt;

    private LocalDateTime createdAt;
}