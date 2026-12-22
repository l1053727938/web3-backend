package com.ray.web3.controller;

import com.ray.web3.model.vo.ApiResponse;
import com.ray.web3.model.vo.SweepBatchVO;
import com.ray.web3.model.vo.SweepRunResult;
import com.ray.web3.service.SweepService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 归集接口（第 6 周 Day 5-6）
 * <p>
 * 手动触发一轮归集、查询批次与明细。服务受 {@code web3.sweep.enabled} 门控；
 * 关闭时手动触发返回 DISABLED，不会发交易。
 */
@Tag(name = "归集", description = "用户充值地址 ERC-20 余额归集到平台地址")
@RestController
@RequestMapping("/api/chain/sweep")
@RequiredArgsConstructor
public class SweepController {

    private final SweepService sweepService;

    @Operation(summary = "手动执行一轮归集",
            description = "扫描 USER 充值地址 → dust 三条件 → 逐笔 ERC-20 transfer。"
                    + "web3.sweep.enabled=false 时返回 DISABLED，不发交易")
    @PostMapping("/run")
    public ApiResponse<SweepRunResult> run() {
        return ApiResponse.ok(sweepService.runOnce());
    }

    @Operation(summary = "查询归集批次与明细",
            description = "按批次号（SW 前缀）返回 sweep_batch 与全部 sweep_item")
    @GetMapping("/batch/{batchNo}")
    public ApiResponse<SweepBatchVO> batch(@PathVariable String batchNo) {
        return ApiResponse.ok(sweepService.queryBatch(batchNo));
    }
}