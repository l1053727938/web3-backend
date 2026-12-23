package com.ray.web3.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDateTime;

/**
 * 提币交易记录实体（第 3 周：写与发交易）
 * <p>
 * 生命周期贯穿“构造 → 签名 → 广播 → 追踪 → (加速/替换)”；{@code status} 单向流转见 {@code WithdrawConsts.Status}。
 * 先落库（INIT）再广播，广播结果不确定时依据本行 nonce 上链查询判定，避免盲目重试导致双发。
 * 因 {@code uk_chain_wallet_nonce} 唯一键限制，一笔提币全生命周期只有一行：加速是原地换 {@code transaction_hash}
 * 与 {@code gas_price}，而非另插一行同 nonce 记录
 */
@Data
@TableName("withdraw_record")
public class WithdrawRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 提币单号（对外业务主键，WD 前缀） */
    private String withdrawNo;

    /** 链 ID */
    private Long chainId;

    /** 代币合约地址（小写） */
    private String contractAddress;

    /** 发起方热钱包地址 */
    private String fromAddress;

    /** 提币目标地址 */
    private String toAddress;

    /** 链上实际转出净额（最小单位整数字符串，容纳 uint256 全量）；申请总额 = rawValue 对应的展示额 + fee */
    private String rawValue;

    /** 用户提币手续费（代币展示精度，平台收入）；链下记 (FEE, withdrawNo) 分录，老数据为 0 */
    private BigDecimal fee;

    /** 链上真实 gas 消耗（ETH 展示精度，平台支出）；终态确认后按 gasUsed × effectiveGasPrice 回填，老数据为 0 */
    private BigDecimal gasCost;

    /** 本笔交易占用的 Nonce */
    private BigInteger nonce;

    /** 估算并加安全垫后的 gas 上限 */
    private BigInteger gasLimit;

    /** gas 单价（wei）：首次广播价，发生加速后为最新一笔的提价值 */
    private BigInteger gasPrice;

    /** 已提价重播次数：达 accelerate-max-count 即停止自动加速（防无限提价烧 ETH） */
    private Integer accelerateCount;

    /** 当前生效的交易哈希（加速重播后被同 Nonce 的新交易哈希原地替换） */
    private String transactionHash;

    /** 提币状态，取值见 {@code WithdrawConsts.Status} */
    private String status;

    /** 失败/拒绝原因 */
    private String errorMessage;

    /** 解冻补偿状态：NONE=未处理/无需补偿，REFUNDED=已调用账本解冻（避免扫描器每轮重复处理） */
    private String refundStatus;

    /** 成功结算状态：NONE=未结算/无需，SETTLED=已扣减用户 FROZEN 并恢复平台负债 */
    private String settleStatus;

    private LocalDateTime updatedAt;

    private LocalDateTime createdAt;
}
