-- ============================================================================
-- 2026-12-21：Gas 水位补充交易
--
-- 背景：热钱包 ETH 低于水位阈值时，从归集账户转原生 ETH 补充。
--   1. gas_refill_nonce：补充账户独立 nonce 游标，与 wallet_nonce 完全隔离；
--   2. gas_refill_tx：补充交易任务表，hash 只写本表，绝不写 withdraw_record。
-- 兼容：新表，直接执行即可；已存在时先删除 IF NOT EXISTS 相关的重复执行风险由运维确认。
-- ============================================================================

USE web3_backend;

CREATE TABLE IF NOT EXISTS gas_refill_nonce
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    chain_id   BIGINT      NOT NULL,
    address    VARCHAR(64) NOT NULL,
    next_nonce BIGINT      NOT NULL,
    updated_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_refill_chain_address (chain_id, address)
) ENGINE = InnoDB COMMENT ='Gas 补充账户的 Nonce 分配游标（与提币 nonce 隔离）';

CREATE TABLE IF NOT EXISTS gas_refill_tx
(
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    refill_no        VARCHAR(64)   NOT NULL,
    chain_id         BIGINT        NOT NULL,
    from_address     VARCHAR(64)   NOT NULL,
    to_address       VARCHAR(64)   NOT NULL,
    amount_wei       VARCHAR(78)   NOT NULL,
    gas_price        VARCHAR(78)   NOT NULL,
    gas_limit        BIGINT        NOT NULL,
    nonce            BIGINT        NOT NULL,
    raw_tx           VARCHAR(4096)          DEFAULT NULL,
    transaction_hash VARCHAR(80)            DEFAULT NULL,
    status           VARCHAR(24)   NOT NULL DEFAULT 'INIT',
    error_message    VARCHAR(512)           DEFAULT NULL,
    updated_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_refill_no (refill_no),
    UNIQUE KEY uk_refill_chain_from_nonce (chain_id, from_address, nonce),
    KEY idx_refill_status (status, updated_at)
) ENGINE = InnoDB COMMENT ='Gas 水位补充交易（独立 nonce / 独立追踪）';