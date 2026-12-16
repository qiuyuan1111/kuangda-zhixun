-- 模块 A V0.2 增量评审迁移（R08）
-- 原 V20261215_001 与 V20261216_002 保持不变；本迁移仅新增移交期望工单版本列。
SET SESSION time_zone = '+00:00';

ALTER TABLE `notice_error_handover`
  ADD COLUMN `expected_ticket_version` BIGINT UNSIGNED NOT NULL DEFAULT 1
    COMMENT '模块 E 移交时期望的工单版本（R08 幂等与对账）' AFTER `orig_notice_version`;
