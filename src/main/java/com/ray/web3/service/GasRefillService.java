package com.ray.web3.service;

import com.ray.web3.model.entity.GasRefillTx;
import com.ray.web3.model.vo.GasRefillResult;

/**
 * Gas 水位补充（第 6 周 Day 3-4）
 * <p>
 * 热钱包 ETH 低于水位阈值时，从归集账户转原生 ETH；补充交易使用独立 nonce 表，
 * hash 只写 {@code gas_refill_tx}，绝不写 {@code withdraw_record}。
 * 真正的定时触发由 {@code GasWaterLevelJob} 负责，本服务可被手动触发。
 */
public interface GasRefillService {

    /**
     * 执行一轮补充检查：先重试 INIT 裸交易，再判断在途/水位/归集余额，最后发送。
     *
     * @return 本轮结论；不会被“无需补充”当作异常抛出
     */
    GasRefillResult runOnce();

    /** 按补充单号查询任务记录 */
    GasRefillTx query(String refillNo);
}