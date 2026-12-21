package com.ray.web3.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigInteger;
import java.time.LocalDateTime;

/**
 * Gas 水位补充交易记录（第 6 周 Day 3-4）
 * <p>
 * 热钱包 ETH 低于阈值时，从归集账户转原生 ETH；本表是独立任务表，
 * {@code transaction_hash} 只写这里，绝不写 {@code withdraw_record.transaction_hash}。
 * {@code raw_tx} 保存已签名裸交易：广播结果不确定时可原样重发，不用换 nonce/重新签名。
 */
@Data
@TableName("gas_refill_tx")
public class GasRefillTx {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 补充单号（GR 前缀） */
    private String refillNo;

    /** 链 ID */
    private Long chainId;

    /** 归集/补充账户地址（小写） */
    private String fromAddress;

    /** 热钱包地址（小写） */
    private String toAddress;

    /** 补充金额（wei，字符串） */
    private String amountWei;

    /** gas 单价（wei，字符串） */
    private String gasPrice;

    /** gas 上限（原生转账固定 21000） */
    private Long gasLimit;

    /** 补充账户独立 Nonce */
    private BigInteger nonce;

    /** 已签名裸交易（0x hex）；网络不确定时原样重发 */
    private String rawTx;

    /** 链上交易哈希（只写本表） */
    private String transactionHash;

    /** 状态：INIT/BROADCAST/SUCCESS/FAILED */
    private String status;

    /** 失败/拒绝原因 */
    private String errorMessage;

    private LocalDateTime updatedAt;

    private LocalDateTime createdAt;
}