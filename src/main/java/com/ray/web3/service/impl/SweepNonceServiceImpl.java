package com.ray.web3.service.impl;

import com.ray.web3.mapper.SweepNonceMapper;
import com.ray.web3.service.SweepNonceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;

import java.math.BigInteger;

/**
 * 归集来源地址 Nonce 管理实现（第 6 周 Day 5-6）
 * <p>
 * 同款“锁行读 → +1 写回”，表独立；每个来源地址各自一条序列。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SweepNonceServiceImpl implements SweepNonceService {

    private static final BigInteger ONE = BigInteger.ONE;

    private final SweepNonceMapper sweepNonceMapper;
    private final Web3j web3j;
    private final TransactionTemplate transactionTemplate;

    @Override
    public BigInteger allocateNext(long chainId, String address) {
        String lower = address.toLowerCase();
        ensureSeeded(chainId, lower);
        BigInteger allocated = transactionTemplate.execute(status -> {
            BigInteger current = sweepNonceMapper.selectForUpdate(chainId, lower);
            if (current == null) {
                throw new IllegalStateException("sweep_nonce 行在锁定期被删除, address=" + lower);
            }
            sweepNonceMapper.updateNext(chainId, lower, current.add(ONE));
            return current;
        });
        log.debug("[sweep] 分配来源地址 Nonce chain={} addr={} nonce={}", chainId, lower, allocated);
        return allocated;
    }

    @Override
    public BigInteger peek(long chainId, String address) {
        String lower = address.toLowerCase();
        ensureSeeded(chainId, lower);
        return sweepNonceMapper.selectCurrent(chainId, lower);
    }

    @Override
    public void reallocateAfterReject(long chainId, String address) {
        String lower = address.toLowerCase();
        BigInteger chainNonce = chainPendingNonce(lower);
        transactionTemplate.execute(status -> {
            BigInteger current = sweepNonceMapper.selectForUpdate(chainId, lower);
            if (current != null && chainNonce.compareTo(current) < 0) {
                sweepNonceMapper.updateNext(chainId, lower, chainNonce);
                log.info("[sweep] 广播被拒，来源 Nonce 回拨 chain={} addr={} from={} to={}",
                        chainId, lower, current, chainNonce);
            }
            return null;
        });
    }

    @Override
    public BigInteger chainPendingNonce(String address) {
        try {
            return web3j.ethGetTransactionCount(address, DefaultBlockParameterName.PENDING)
                    .send().getTransactionCount();
        } catch (Exception e) {
            throw new IllegalStateException("查询归集来源 pending Nonce 失败: " + e.getMessage(), e);
        }
    }

    private void ensureSeeded(long chainId, String lowerAddress) {
        if (sweepNonceMapper.selectCurrent(chainId, lowerAddress) == null) {
            BigInteger seed = chainPendingNonce(lowerAddress);
            int inserted = sweepNonceMapper.insertIgnore(chainId, lowerAddress, seed);
            log.info("[sweep] 初始化来源 Nonce 游标 chain={} addr={} seed={} inserted={}",
                    chainId, lowerAddress, seed, inserted);
        }
    }
}