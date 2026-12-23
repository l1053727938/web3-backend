package com.ray.web3.util;

import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.utils.Numeric;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * 链上真实 gas 成本换算（第 7 周 Day 1-2）
 * <p>
 * 与用户手续费完全分开：
 * <ul>
 *   <li>{@code fee}：平台向用户收的手续费（代币展示精度，平台收入，链下账本 FEE 分录）；</li>
 *   <li>{@code gas_cost}：链上真实消耗的原生 ETH（平台支出，随拥堵浮动，由收据回填）。</li>
 * </ul>
 * 计算公式：{@code gas_cost = gasUsed × effectiveGasPrice}（EIP-1559 实际成交单价），
 * 收据没有 effectiveGasPrice（旧节点/legacy 字段缺失）时回退 {@code withdraw_record.gas_price}。
 * 收据缺 gasUsed 或价格不可得时返回 null，调用方保持默认 0，绝不猜测。
 * <p>
 * 纯函数，不碰 RPC/DB，便于单测。
 */
public final class GasCostUtils {

    private GasCostUtils() {
    }

    /**
     * 按收据计算本次链上 gas 成本（ETH 展示精度，scale = 18）。
     *
     * @param receipt           交易收据（可为 null）
     * @param fallbackGasPrice  收据无 effectiveGasPrice 时的回退单价（wei，可为 null）
     * @return ETH 展示金额；无法计算时返回 null
     */
    public static BigDecimal gasCostEth(TransactionReceipt receipt, BigInteger fallbackGasPrice) {
        if (receipt == null) {
            return null;
        }
        String rawGasUsed = receipt.getGasUsedRaw();
        if (rawGasUsed == null || rawGasUsed.isBlank()) {
            return null;
        }
        BigInteger gasUsed;
        try {
            gasUsed = receipt.getGasUsed();
        } catch (RuntimeException e) {
            return null;
        }
        if (gasUsed == null || gasUsed.signum() <= 0) {
            return null;
        }
        BigInteger effectivePrice = decodeQuantityOrNull(receipt.getEffectiveGasPrice());
        BigInteger price = effectivePrice != null ? effectivePrice : fallbackGasPrice;
        if (price == null || price.signum() < 0) {
            return null;
        }
        return MoneyUtils.toDisplay(gasUsed.multiply(price), MoneyUtils.SCALE);
    }

    private static BigInteger decodeQuantityOrNull(String hexQuantity) {
        if (hexQuantity == null || hexQuantity.isBlank()) {
            return null;
        }
        try {
            return Numeric.decodeQuantity(hexQuantity.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }
}
