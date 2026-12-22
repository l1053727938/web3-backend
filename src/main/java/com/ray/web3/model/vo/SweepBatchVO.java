package com.ray.web3.model.vo;

import com.ray.web3.model.entity.SweepBatch;
import com.ray.web3.model.entity.SweepItem;

import java.util.List;

/**
 * 归集批次与明细（第 6 周 Day 5-6）
 */
public record SweepBatchVO(SweepBatch batch, List<SweepItem> items) {
}