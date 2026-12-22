package com.ray.web3.service;

import java.math.BigInteger;

/**
 * 归集来源地址 Nonce 管理（第 6 周 Day 5-6）
 * <p>
 * 每个用户充值地址一条游标，独立表 {@code sweep_nonce}，与提币/补充 nonce 完全隔离。
 */
public interface SweepNonceService {

    BigInteger allocateNext(long chainId, String address);

    BigInteger peek(long chainId, String address);

    void reallocateAfterReject(long chainId, String address);

    BigInteger chainPendingNonce(String address);
}