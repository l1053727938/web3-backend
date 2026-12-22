package com.ray.web3.service;

import java.math.BigInteger;

/**
 * ERC-20 余额查询（第 6 周 Day 5-6）
 * <p>
 * 归集扫描需要知道每个充值地址在目标 token 上的真实余额。
 */
public interface TokenBalanceService {

    /**
     * {@code balanceOf(owner)}。
     *
     * @return 最小单位余额；合约未实现/revert 返回 0
     * @throws IllegalStateException 节点/网络错误（调用方按单个地址跳过）
     */
    BigInteger balanceOf(String contractAddress, String owner);
}