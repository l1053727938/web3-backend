package com.ray.web3.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 用户提币申请请求体（第 5 周：提币冻结链路）
 * <p>
 * 与低层 {@link WithdrawSubmitRequest} 的区别：带 {@code userId}/{@code currency}，
 * 服务会先落 INIT、再冻结用户账本可用余额，最后才广播。
 *
 * @param userId        用户 ID（账本 account.user_id）
 * @param tokenContract 代币合约地址（0x 前缀，大小写不限）
 * @param recipient     提币目标地址
 * @param rawValue      申请总额（代币最小单位，十进制正整数字符串；扣除 feeRaw 后的净额上链）
 * @param feeRaw        手续费（代币最小单位，十进制正整数字符串，可省略/默认 0；必须小于 rawValue）
 * @param currency      币种符号（与合约配置一致，如 USDT）
 */
public record WithdrawApplyRequest(
        @NotNull @Positive Long userId,
        @NotBlank String tokenContract,
        @NotBlank String recipient,
        @NotBlank String rawValue,
        String feeRaw,
        @NotBlank @Size(max = 16) String currency) {
}