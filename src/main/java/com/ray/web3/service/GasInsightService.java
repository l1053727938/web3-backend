package com.ray.web3.service;

import com.ray.web3.model.vo.Eip1559FeeVO;
import com.ray.web3.model.vo.GasWaterLevelVO;

/**
 * Gas 水位与 EIP-1559 费用查询（第 6 周 Day 1-2）
 * <p>
 * 只读能力：水位阈值按“还能支撑 N 笔提币”折算；EIP-1559 费用按
 * {@code maxFee = 2 × baseFee + priorityFee} 给出建议。真正的自动补充 Job 属 Day 3-4，
 * type-2 签名改造属第 7 周 Day 3-4。
 */
public interface GasInsightService {

    /** 热钱包 ETH 水位：余额、阈值、缺口与是否需要补充 */
    GasWaterLevelVO waterLevel();

    /** 最新 baseFee 与建议的 EIP-1559 费用 */
    Eip1559FeeVO eip1559Fees();
}