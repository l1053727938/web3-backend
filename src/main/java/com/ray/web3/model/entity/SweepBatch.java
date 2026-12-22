package com.ray.web3.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 归集批次（第 6 周 Day 5-6）
 * <p>
 * 单批次单币种；明细 {@link SweepItem} 逐笔发送 ERC-20 transfer。
 */
@Data
@TableName("sweep_batch")
public class SweepBatch {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 归集批次号（SW 前缀） */
    private String batchNo;

    private Long chainId;

    /** 币种符号（同一批次单币种） */
    private String currency;

    /** 代币合约地址（小写） */
    private String contractAddress;

    /** 归集目标地址 */
    private String toAddress;

    /** 批次总金额（展示精度字符串） */
    private String totalAmount;

    /** 批次总金额（最小单位整数字符串） */
    private String totalRawAmount;

    /** 明细数 */
    private Integer itemCount;

    /** INIT/SENT/SUCCESS/PARTIAL/FAILED */
    private String status;

    private String errorMessage;

    private LocalDateTime updatedAt;

    private LocalDateTime createdAt;
}