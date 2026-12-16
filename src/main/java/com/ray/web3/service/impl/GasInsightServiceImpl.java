package com.ray.web3.service.impl;

import com.ray.web3.config.GasProperties;
import com.ray.web3.config.WithdrawProperties;
import com.ray.web3.model.vo.Eip1559FeeVO;
import com.ray.web3.model.vo.GasWaterLevelVO;
import com.ray.web3.service.ChainService;
import com.ray.web3.service.GasEstimateService;
import com.ray.web3.service.GasInsightService;
import com.ray.web3.util.Eip1559FeeCalculator;
import com.ray.web3.util.GasWaterLevelCalculator;
import com.ray.web3.util.TransactionSigner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigInteger;

/**
 * Gas 水位与 EIP-1559 费用查询实现（第 6 周 Day 1-2）
 * <p>
 * 水位用热钱包私钥现算地址，不额外存一份“热钱包地址”配置，避免配置漂移。
 * gasPrice 用 {@link GasEstimateService#currentGasPrice()}（含安全系数），阈值偏保守。
 * 本服务受 {@code web3.withdraw.enabled} 门控：没有热钱包就没有水位。
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "web3.withdraw", name = "enabled", havingValue = "true")
public class GasInsightServiceImpl implements GasInsightService {

    private final ChainService chainService;
    private final GasEstimateService gasEstimateService;
    private final WithdrawProperties withdrawProperties;
    private final GasProperties gasProperties;

    @Override
    public GasWaterLevelVO waterLevel() {
        String privateKey = withdrawProperties.getHotWalletPrivateKey();
        if (privateKey == null || privateKey.isBlank()) {
            throw new IllegalStateException("未配置热钱包私钥（web3.withdraw.hot-wallet-private-key），无法计算 Gas 水位");
        }
        String address = TransactionSigner.addressOf(TransactionSigner.credentialsOf(privateKey));
        BigInteger balanceWei = chainService.getBalance(address).wei();
        BigInteger gasPriceWei = gasEstimateService.currentGasPrice();

        GasProperties.WaterLevel config = gasProperties.getWaterLevel();
        GasWaterLevelCalculator.Result result = GasWaterLevelCalculator.evaluate(
                balanceWei, gasPriceWei, config.getAvgWithdrawGas(), config.getTargetWithdrawals());
        log.debug("[gas-water] address={} balanceWei={} gasPrice={} threshold={} deficit={}",
                address, balanceWei, gasPriceWei, result.thresholdWei(), result.deficitWei());
        return new GasWaterLevelVO(address, balanceWei, gasPriceWei,
                config.getAvgWithdrawGas(), config.getTargetWithdrawals(),
                result.thresholdWei(), result.deficitWei(), result.needsTopUp());
    }

    @Override
    public Eip1559FeeVO eip1559Fees() {
        BigInteger baseFeeWei = chainService.baseFee();
        BigInteger priorityFeeWei = chainService.maxPriorityFeePerGas();
        Eip1559FeeCalculator.Fees fees = Eip1559FeeCalculator.suggest(baseFeeWei, priorityFeeWei);
        // 公式保证 maxFee >= baseFee；显式校验一次，防以后改公式时静默发出进不了块的交易
        Eip1559FeeCalculator.requireSendable(fees, baseFeeWei);
        return new Eip1559FeeVO(baseFeeWei, priorityFeeWei, fees.maxFeePerGas());
    }
}