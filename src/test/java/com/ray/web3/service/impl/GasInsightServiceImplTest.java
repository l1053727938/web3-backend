package com.ray.web3.service.impl;

import com.ray.web3.config.GasProperties;
import com.ray.web3.config.WithdrawProperties;
import com.ray.web3.model.vo.BalanceVO;
import com.ray.web3.model.vo.Eip1559FeeVO;
import com.ray.web3.model.vo.GasWaterLevelVO;
import com.ray.web3.service.ChainService;
import com.ray.web3.service.GasEstimateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * Gas 水位 / EIP-1559 查询服务单测（第 6 周 Day 1-2）
 */
@ExtendWith(MockitoExtension.class)
class GasInsightServiceImplTest {

    private static final String ANVIL_PK =
            "0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80";
    private static final String ANVIL_ADDR = "0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266";
    private static final BigInteger GWEI = BigInteger.valueOf(1_000_000_000L);

    @Mock
    private ChainService chainService;
    @Mock
    private GasEstimateService gasEstimateService;

    private WithdrawProperties withdrawProperties;
    private GasInsightServiceImpl service;

    @BeforeEach
    void setUp() {
        withdrawProperties = new WithdrawProperties();
        withdrawProperties.setHotWalletPrivateKey(ANVIL_PK);
        service = new GasInsightServiceImpl(chainService, gasEstimateService,
                withdrawProperties, new GasProperties());
    }

    @Test
    void 水位按N乘平均gas乘gasPrice计算() {
        BigInteger balance = new BigInteger("1000000000000000000");
        when(chainService.getBalance(ANVIL_ADDR))
                .thenReturn(new BalanceVO(ANVIL_ADDR, balance, new BigDecimal("1")));
        when(gasEstimateService.currentGasPrice())
                .thenReturn(BigInteger.valueOf(20).multiply(GWEI));

        GasWaterLevelVO vo = service.waterLevel();

        assertThat(vo.address()).isEqualTo(ANVIL_ADDR);
        assertThat(vo.balanceWei()).isEqualTo(new BigInteger("1000000000000000000"));
        assertThat(vo.thresholdWei()).isEqualTo(new BigInteger("60000000000000000"));
        assertThat(vo.deficitWei()).isZero();
        assertThat(vo.needsTopUp()).isFalse();
    }

    @Test
    void EIP1559费用按两倍baseFee加priorityFee() {
        when(chainService.baseFee()).thenReturn(BigInteger.valueOf(20).multiply(GWEI));
        when(chainService.maxPriorityFeePerGas()).thenReturn(BigInteger.valueOf(2).multiply(GWEI));

        Eip1559FeeVO vo = service.eip1559Fees();

        assertThat(vo.baseFeeWei()).isEqualTo(new BigInteger("20000000000"));
        assertThat(vo.priorityFeeWei()).isEqualTo(new BigInteger("2000000000"));
        assertThat(vo.maxFeePerGasWei()).isEqualTo(new BigInteger("42000000000"));
    }

    @Test
    void 未配置热钱包私钥时水位置询失败() {
        withdrawProperties.setHotWalletPrivateKey("");

        assertThatThrownBy(() -> service.waterLevel())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("热钱包私钥");
    }
}