package com.ray.web3.service;

import com.ray.web3.model.vo.BalanceVO;
import com.ray.web3.model.vo.ChainStatusVO;

import java.math.BigInteger;

public interface ChainService {

    /** 链上状态：客户端版本、链ID、最新区块、Gas Price */
    ChainStatusVO status();

    /** 最新区块高度 */
    BigInteger latestBlockNumber();

    /** 地址余额 */
    BalanceVO getBalance(String address);

    /**
     * 最新区块的 EIP-1559 baseFee（wei）。
     *
     * @throws IllegalStateException 链不支持 EIP-1559（区块无 baseFeePerGas）或 RPC 失败
     */
    BigInteger baseFee();

    /** eth_maxPriorityFeePerGas：节点建议的验证者小费（wei） */
    BigInteger maxPriorityFeePerGas();
}
