-- ============================================================================
-- 2026-12-21：归集（Sweep）
--
-- 背景：用户充值地址上的 ERC-20 余额达到下限后，逐笔归集到平台热钱包/归集账户。
--   1. sweep_nonce：每个来源地址独立 nonce，与提币/补充 nonce 隔离；
--   2. sweep_batch：单批次单币种，记录总金额/明细数/状态；
--   3. sweep_item：逐笔 ERC-20 transfer，含 raw_tx 供网络不确定时原样重发。
-- 兼容：新表，直接执行即可。
-- ============================================================================

USE web3_backend;

CREATE TABLE IF NOT EXISTS sweep_nonce
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    chain_id   BIGINT      NOT NULL,
    address    VARCHAR(64) NOT NULL,
    next_nonce BIGINT      NOT NULL,
    updated_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_sweep_chain_address (chain_id, address)
) ENGINE = InnoDB COMMENT ='归集来源地址的 Nonce 分配游标（与提币/补充隔离）';

CREATE TABLE IF NOT EXISTS sweep_batch
(
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    batch_no         VARCHAR(64)   NOT NULL,
    chain_id         BIGINT        NOT NULL,
    currency         VARCHAR(32)   NOT NULL,
    contract_address VARCHAR(64)   NOT NULL,
    to_address       VARCHAR(64)   NOT NULL,
    total_amount     VARCHAR(78)   NOT NULL,
    total_raw_amount VARCHAR(78)   NOT NULL,
    item_count       INT           NOT NULL,
    status           VARCHAR(24)   NOT NULL DEFAULT 'INIT',
    error_message    VARCHAR(512)           DEFAULT NULL,
    updated_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_sweep_batch_no (batch_no),
    KEY idx_sweep_batch_status (status, updated_at)
) ENGINE = InnoDB COMMENT ='归集批次（逐笔归集，单批次单币种）';

CREATE TABLE IF NOT EXISTS sweep_item
(
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    batch_no         VARCHAR(64)   NOT NULL,
    chain_id         BIGINT        NOT NULL,
    currency         VARCHAR(32)   NOT NULL,
    contract_address VARCHAR(64)   NOT NULL,
    from_address     VARCHAR(64)   NOT NULL,
    to_address       VARCHAR(64)   NOT NULL,
    amount           VARCHAR(78)   NOT NULL,
    raw_amount       VARCHAR(78)   NOT NULL,
    nonce            BIGINT                 DEFAULT NULL,
    gas_price        VARCHAR(78)            DEFAULT NULL,
    gas_limit        BIGINT                 DEFAULT NULL,
    raw_tx           VARCHAR(4096)          DEFAULT NULL,
    tx_hash          VARCHAR(80)            DEFAULT NULL,
    status           VARCHAR(24)   NOT NULL DEFAULT 'INIT',
    error_message    VARCHAR(512)           DEFAULT NULL,
    updated_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_sweep_item_source_token (batch_no, from_address, contract_address),
    KEY idx_sweep_item_status (status, updated_at)
) ENGINE = InnoDB COMMENT ='归集明细（ERC-20 transfer，逐笔发送）';