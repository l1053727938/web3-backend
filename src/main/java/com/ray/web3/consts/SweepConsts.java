package com.ray.web3.consts;

/**
 * 归集常量（第 6 周 Day 5-6）
 */
public final class SweepConsts {

    /** 归集批次号前缀 */
    public static final String BATCH_NO_PREFIX = "SW";

    private SweepConsts() {
    }

    /** 批次状态 */
    public static final class BatchStatus {
        public static final String INIT = "INIT";
        public static final String SENT = "SENT";
        public static final String SUCCESS = "SUCCESS";
        public static final String PARTIAL = "PARTIAL";
        public static final String FAILED = "FAILED";

        private BatchStatus() {
        }
    }

    /** 明细状态 */
    public static final class ItemStatus {
        public static final String INIT = "INIT";
        public static final String BROADCAST = "BROADCAST";
        public static final String SUCCESS = "SUCCESS";
        public static final String FAILED = "FAILED";

        private ItemStatus() {
        }
    }
}