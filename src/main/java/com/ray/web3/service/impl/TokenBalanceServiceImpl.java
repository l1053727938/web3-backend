package com.ray.web3.service.impl;

import com.ray.web3.service.TokenBalanceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;

import java.math.BigInteger;
import java.util.Collections;
import java.util.List;

/**
 * ERC-20 余额查询实现（第 6 周 Day 5-6）
 * <p>
 * 只读 eth_call；revert/空返回按 0 处理，网络错误抛出由归集扫描按单个地址跳过。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TokenBalanceServiceImpl implements TokenBalanceService {

    private static final List<TypeReference<?>> BALANCE_OUTPUT =
            Collections.singletonList(new TypeReference<Uint256>() {
            });

    private final Web3j web3j;

    @Override
    public BigInteger balanceOf(String contractAddress, String owner) {
        String contract = contractAddress.toLowerCase();
        String ownerLower = owner.toLowerCase();
        Function function = new Function(
                "balanceOf",
                List.of(new Address(ownerLower)),
                BALANCE_OUTPUT);
        String data = FunctionEncoder.encode(function);
        EthCall response;
        try {
            response = web3j.ethCall(
                    Transaction.createEthCallTransaction(null, contract, data),
                    DefaultBlockParameterName.LATEST).send();
        } catch (Exception e) {
            throw new IllegalStateException("balanceOf 查询失败 contract=" + contract
                    + " owner=" + ownerLower + ": " + e.getMessage(), e);
        }
        if (response.hasError() || response.isReverted()) {
            log.debug("[sweep] balanceOf revert/error，按 0 处理 contract={} owner={} reason={}",
                    contract, ownerLower, response.getError() != null
                            ? response.getError().getMessage() : "reverted");
            return BigInteger.ZERO;
        }
        String value = response.getValue();
        if (value == null || value.isBlank() || "0x".equals(value)) {
            return BigInteger.ZERO;
        }
        List<Type> decoded = FunctionReturnDecoder.decode(value, function.getOutputParameters());
        return decoded.isEmpty() ? BigInteger.ZERO : ((Uint256) decoded.getFirst()).getValue();
    }
}