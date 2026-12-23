package com.ray.web3.util;

import org.junit.jupiter.api.Test;
import org.web3j.protocol.core.methods.response.TransactionReceipt;

import java.math.BigDecimal;
import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 链上真实 gas 成本换算单测（第 7 周 Day 1-2）
 * <p>
 * 与手续费分开：gas_cost = gasUsed × effectiveGasPrice → ETH 展示精度；缺字段不猜测。
 */
class GasCostUtilsTest {

    @Test
    void 优先使用收据实际成交价_换算ETH展示精度() {
        // 30,000 gas × 20 gwei = 600,000,000,000,000 wei = 0.0006 ETH
        TransactionReceipt receipt = receipt("0x7530", "0x4a817c800");
        BigDecimal fallback = new BigDecimal("999000000000"); // 故意给不同回退价

        BigDecimal cost = GasCostUtils.gasCostEth(receipt, BigInteger.valueOf(999_000_000_000L));

        assertThat(cost).isEqualByComparingTo("0.0006");
        assertThat(cost.scale()).isEqualTo(MoneyUtils.SCALE);
        assertThat(cost).isNotEqualByComparingTo(fallback);
    }

    @Test
    void 收据缺成交价时回退记录gasPrice() {
        TransactionReceipt receipt = receipt("0x7530", null);

        BigDecimal cost = GasCostUtils.gasCostEth(receipt, BigInteger.valueOf(20_000_000_000L));

        assertThat(cost).isEqualByComparingTo("0.0006");
    }

    @Test
    void 收据缺gasUsed或null收据返回null不猜测() {
        assertThat(GasCostUtils.gasCostEth(null, BigInteger.TEN)).isNull();
        assertThat(GasCostUtils.gasCostEth(receipt(null, "0x4a817c800"), BigInteger.TEN)).isNull();
        assertThat(GasCostUtils.gasCostEth(receipt("", "0x4a817c800"), BigInteger.TEN)).isNull();
        assertThat(GasCostUtils.gasCostEth(receipt("0x0", "0x4a817c800"), BigInteger.TEN)).isNull();
    }

    @Test
    void 成交价非法且无回退价时返回null() {
        TransactionReceipt receipt = receipt("0x7530", "not-hex");

        assertThat(GasCostUtils.gasCostEth(receipt, null)).isNull();
    }

    private static TransactionReceipt receipt(String gasUsedHex, String effectiveGasPriceHex) {
        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setGasUsed(gasUsedHex);
        receipt.setEffectiveGasPrice(effectiveGasPriceHex);
        return receipt;
    }
}
