package com.ray.web3.consts;

/**
 * Gas 水位补充常量（第 6 周 Day 3-4）
 */
public final class GasRefillConsts {

    /** 补充单号前缀：GR + 时间戳 + 随机段 */
    public static final String REFILL_NO_PREFIX = "GR";

    /** 原生 ETH 转账固定 gas：21000 */
    public static final long NATIVE_TRANSFER_GAS_LIMIT = 21_000L;

    private GasRefillConsts() {
    }

    /** 补充交易状态：INIT → BROADCAST → SUCCESS/FAILED */
    public static final class Status {
        public static final String INIT = "INIT";
        public static final String BROADCAST = "BROADCAST";
        public static final String SUCCESS = "SUCCESS";
        public static final String FAILED = "FAILED";

        private Status() {
        }
    }
}