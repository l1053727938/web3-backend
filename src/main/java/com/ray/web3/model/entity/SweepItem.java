package com.ray.web3.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigInteger;
import java.time.LocalDateTime;

/**
 * 归集明细（第 6 周 Day 5-6）
 * <p>
 * 一笔明细 = 一个来源地址向归集目标发送一次 ERC-20 {@code transfer}；
 * {@code raw_tx} 保留已签名裸交易，网络不确定时可原样重发。
 */
@Data
@TableName("sweep_item")
public class SweepItem {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String batchNo;

    private Long chainId;

    private String currency;

    /** 代币合约地址（小写） */
    private String contractAddress;

    /** 归集来源地址（用户充值地址） */
    private String fromAddress;

    /** 归集目标地址 */
    private String toAddress;

    /** 金额（展示精度字符串） */
    private String amount;

    /** 金额（最小单位整数字符串） */
    private String rawAmount;

    private BigInteger nonce;

    /** gas 单价（wei 字符串） */
    private String gasPrice;

    private Long gasLimit;

    /** 已签名裸交易 */
    private String rawTx;

    /** 链上交易哈希 */
    private String txHash;

    /** INIT/BROADCAST/SUCCESS/FAILED */
    private String status;

    private String errorMessage;

    private LocalDateTime updatedAt;

    private LocalDateTime createdAt;
}