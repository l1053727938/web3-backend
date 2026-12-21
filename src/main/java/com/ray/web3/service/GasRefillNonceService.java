package com.ray.web3.service;

import java.math.BigInteger;

/**
 * 补充账户 Nonce 管理（第 6 周 Day 3-4）
 * <p>
 * 与 {@link NonceManagerService}（提币热钱包）完全隔离：独立表 {@code gas_refill_nonce}，
 * 避免补充交易和提币共用计数器互抢 Nonce。分配必须在事务内行锁完成。
 */
public interface GasRefillNonceService {

    /** 分配下一个 Nonce（分配即推进，行锁串行化） */
    BigInteger allocateNext(long chainId, String address);

    /** 无锁预览当前游标（观测用） */
    BigInteger peek(long chainId, String address);

    /** 广播被节点确定性拒绝后回拨到链上 pending（只回拨，不前进） */
    void reallocateAfterReject(long chainId, String address);

    /** 链上 pending Nonce（种子/校准用） */
    BigInteger chainPendingNonce(String address);
}