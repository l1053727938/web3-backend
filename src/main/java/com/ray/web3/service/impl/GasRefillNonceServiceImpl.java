package com.ray.web3.service.impl;

import com.ray.web3.mapper.GasRefillNonceMapper;
import com.ray.web3.service.GasRefillNonceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;

import java.math.BigInteger;

/**
 * 补充账户 Nonce 管理实现（第 6 周 Day 3-4）
 * <p>
 * 与 {@code NonceManagerServiceImpl} 同款：只在“锁行读 → +1 写回”开事务，
 * 链上取种子（RPC）放在事务外。表是独立的 {@code gas_refill_nonce}，与提币零共享。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GasRefillNonceServiceImpl implements GasRefillNonceService {

    private static final BigInteger ONE = BigInteger.ONE;

    private final GasRefillNonceMapper gasRefillNonceMapper;
    private final Web3j web3j;
    private final TransactionTemplate transactionTemplate;

    @Override
    public BigInteger allocateNext(long chainId, String address) {
        String lower = address.toLowerCase();
        ensureSeeded(chainId, lower);
        BigInteger allocated = transactionTemplate.execute(status -> {
            BigInteger current = gasRefillNonceMapper.selectForUpdate(chainId, lower);
            if (current == null) {
                throw new IllegalStateException("gas_refill_nonce 行在锁定期被删除, address=" + lower);
            }
            gasRefillNonceMapper.updateNext(chainId, lower, current.add(ONE));
            return current;
        });
        log.debug("[gas-refill] 分配独立 Nonce chain={} addr={} nonce={}", chainId, lower, allocated);
        return allocated;
    }

    @Override
    public BigInteger peek(long chainId, String address) {
        String lower = address.toLowerCase();
        ensureSeeded(chainId, lower);
        return gasRefillNonceMapper.selectCurrent(chainId, lower);
    }

    @Override
    public void reallocateAfterReject(long chainId, String address) {
        String lower = address.toLowerCase();
        BigInteger chainNonce = chainPendingNonce(lower);
        transactionTemplate.execute(status -> {
            BigInteger current = gasRefillNonceMapper.selectForUpdate(chainId, lower);
            // 明确拒绝：交易没进内存池，游标退回链上 pending 复用该 Nonce；只回拨不前进
            if (current != null && chainNonce.compareTo(current) < 0) {
                gasRefillNonceMapper.updateNext(chainId, lower, chainNonce);
                log.info("[gas-refill] 广播被拒，Nonce 游标回拨 chain={} addr={} from={} to={}",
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
            throw new IllegalStateException("查询补充账户 pending Nonce 失败: " + e.getMessage(), e);
        }
    }

    /** 行不存在时以链上 pending 为种子 INSERT IGNORE；事务外调用，命中已有行零 RPC */
    private void ensureSeeded(long chainId, String lowerAddress) {
        if (gasRefillNonceMapper.selectCurrent(chainId, lowerAddress) == null) {
            BigInteger seed = chainPendingNonce(lowerAddress);
            int inserted = gasRefillNonceMapper.insertIgnore(chainId, lowerAddress, seed);
            log.info("[gas-refill] 初始化独立 Nonce 游标 chain={} addr={} seed={} inserted={}",
                    chainId, lowerAddress, seed, inserted);
        }
    }
}