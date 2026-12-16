-- ============================================================================
-- 2026-12-14：withdraw_record 增加成功结算状态
--
-- 背景：提币链路接入用户资产冻结后，SUCCESS 需要扣减用户 FROZEN、恢复平台代收负债。
--       settle_status 记录该动作是否已完成，扫描器按 (status='SUCCESS', settle_status='NONE')
--       取待结算批次；账本侧用 (WITHDRAW, withdraw_no) 唯一键保证重复结算幂等。
-- 兼容：历史 SUCCESS 记录默认 NONE，扫描器发现无冻结分录后直接置 SETTLED（no-op）。
-- ============================================================================

USE web3_backend;

ALTER TABLE `withdraw_record`
    ADD COLUMN `settle_status` VARCHAR(16) NOT NULL DEFAULT 'NONE'
        COMMENT '成功结算状态：NONE=未结算/无需，SETTLED=已扣减用户冻结并恢复平台负债'
        AFTER `refund_status`,
    ADD KEY `idx_settle` (`status`, `settle_status`);