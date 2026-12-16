package com.ray.web3.controller;

import com.ray.web3.model.vo.ApiResponse;
import com.ray.web3.model.vo.Eip1559FeeVO;
import com.ray.web3.model.vo.GasWaterLevelVO;
import com.ray.web3.service.GasInsightService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Gas 水位 / EIP-1559 查询接口（第 6 周 Day 1-2）
 * <p>
 * 只读：水位阈值 = N × 单笔平均 gas × 当前 gasPrice；EIP-1559 费用 =
 * 2 × baseFee + priorityFee。自动补充 Job 与 type-2 签名在后续 Day/周实现。
 */
@Tag(name = "Gas 水位", description = "热钱包 ETH 水位与 EIP-1559 费用建议")
@RestController
@RequestMapping("/api/chain/gas")
@RequiredArgsConstructor
public class GasController {

    /** 服务受 web3.withdraw.enabled 门控；关闭时接口返回明确提示 */
    private final ObjectProvider<GasInsightService> gasInsightService;

    @Operation(summary = "热钱包 Gas 水位",
            description = "返回热钱包 ETH 余额、目标水位（N × 平均 gas × gasPrice）、缺口与是否需要补充")
    @GetMapping("/water-level")
    public ApiResponse<GasWaterLevelVO> waterLevel() {
        return ApiResponse.ok(requireService().waterLevel());
    }

    @Operation(summary = "EIP-1559 费用建议",
            description = "最新区块 baseFee + 节点建议 priorityFee，返回 maxFee = 2 × baseFee + priorityFee")
    @GetMapping("/eip1559")
    public ApiResponse<Eip1559FeeVO> eip1559Fees() {
        return ApiResponse.ok(requireService().eip1559Fees());
    }

    private GasInsightService requireService() {
        GasInsightService service = gasInsightService.getIfAvailable();
        if (service == null) {
            throw new IllegalStateException("Gas 服务未启用（web3.withdraw.enabled=false）");
        }
        return service;
    }
}