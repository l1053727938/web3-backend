-- ============================================================================
-- 2026-12-23：withdraw_record 增加 fee / gas_cost（第 7 周 Day 1-2 三件事分离）
--
-- 三个数字必须分开：
--   用户申请提现总额 = raw_value + fee
--   raw_value = 链上实际转出的净额（例：提 100、手续费 1 → 链上转 99）
--   fee       = 平台收取的手续费（代币展示精度，平台收入；账本记 (FEE, withdraw_no)）
--   gas_cost  = 链上真实消耗的原生 gas（ETH 展示精度，平台支出；终态确认后回填）
--
-- 背景：手续费是平台内部权益转移，不发生链上交易；gas 是真实支出且随拥堵浮动。
--       两者混在一起，毛利和用户账单永远算不清。
-- 兼容：老数据两列默认 0；老提币没有手续费分录时退款/冲正逻辑自动 no-op。
-- 回滚（按需手工执行）：
--   ALTER TABLE `withdraw_record`
--       MODIFY COLUMN `raw_value` VARCHAR(78) NOT NULL
--           COMMENT '提币金额（最小单位整数字符串，容纳 uint256 全量）',
--       DROP COLUMN `gas_cost`,
--       DROP COLUMN `fee`;
-- ============================================================================

USE web3_backend;

ALTER TABLE `withdraw_record`
    ADD COLUMN `fee` DECIMAL(38,18) NOT NULL DEFAULT 0
        COMMENT '用户提币手续费（代币展示精度，平台收入；链下账本 FEE 分录，老数据默认 0）'
        AFTER `raw_value`,
    ADD COLUMN `gas_cost` DECIMAL(38,18) NOT NULL DEFAULT 0
        COMMENT '链上真实 gas 消耗（ETH 展示精度，平台支出；终态确认后按 gasUsed×effectiveGasPrice 回填，老数据默认 0）'
        AFTER `fee`,
    MODIFY COLUMN `raw_value` VARCHAR(78) NOT NULL
        COMMENT '链上实际转出净额（申请总额 - fee，最小单位整数字符串，容纳 uint256 全量）';
