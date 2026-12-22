package com.ray.web3.service;

import com.ray.web3.model.vo.SweepBatchVO;
import com.ray.web3.model.vo.SweepRunResult;

/**
 * 归集（第 6 周 Day 5-6）
 * <p>
 * 扫描启用 USER 充值地址的 ERC-20 余额，按 dust 三条件生成批次与明细，
 * 每个明细用来源地址私钥签名一笔 {@code transfer(to, rawAmount)} 到归集目标。
 * 逐笔归集，不实现 multicall/disperse 合约。
 */
public interface SweepService {

    /** 执行一轮归集扫描与发送 */
    SweepRunResult runOnce();

    /** 查询批次及明细 */
    SweepBatchVO queryBatch(String batchNo);

    /** 按明细状态重算批次状态（发送后与追踪器使用） */
    void refreshBatchStatus(String batchNo);
}