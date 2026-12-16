-- ============================================================================
-- Flyway Versioned Migration: V20261216_002__add_handover_and_baseline_config.sql
-- Logical Database : campus_resource (Module A - 教室资源与空闲公告管理)
-- Purpose          :
--   1. 新增公告错误人工移交线索与签收回执表 notice_error_handover（FR-E-004 / TC-E-008）
--   2. 初始化生产基线开放规则 RULE-2026-V1.0（不含演示业务数据，符合 DB-STD §5）
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+00:00';

-- 1. D6 扩展表：跨模块公告错误移交线索与签收回执台账（FR-E-004 / TC-E-008）
CREATE TABLE `notice_error_handover` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `handover_id` VARCHAR(36) NOT NULL COMMENT '模块 A 内部移交记录编号（UUID）',
  `ticket_no` VARCHAR(64) NOT NULL COMMENT '模块 E 全局唯一工单号（跨服务逻辑关联，重复移交沿用原工单 TC-E-008）',
  `room_id` VARCHAR(64) NOT NULL COMMENT '涉及教室标识（关联 classroom.room_id）',
  `target_date` DATE NOT NULL COMMENT '涉及公告适用日期（当地时区）',
  `period_pair` VARCHAR(16) NOT NULL COMMENT '涉及教学双节段',
  `orig_notice_version` VARCHAR(36) NULL COMMENT '被指存在错误的原公告版本号',
  `evidence_summary` VARCHAR(1024) NOT NULL COMMENT '模块 E 治理管理员移交的核实依据摘要',
  `handed_over_by` VARCHAR(64) NOT NULL COMMENT '移交人（模块 E 治理管理员标识）',
  `handed_over_at` DATETIME(3) NOT NULL COMMENT '移交时间（UTC）',
  `status` VARCHAR(24) NOT NULL DEFAULT 'RECEIVED' COMMENT '处置状态：RECEIVED/INVESTIGATING/CORRECTED/CLOSED_NO_CHANGE',
  `receiver_id` VARCHAR(64) NULL COMMENT '模块 A 签收资源管理员标识',
  `received_at` DATETIME(3) NULL COMMENT '签收时间（UTC）',
  `corrected_notice_version` VARCHAR(36) NULL COMMENT '若通过核验流程更正公告，记录新发布的 notice_version',
  `resolution_conclusion` VARCHAR(1024) NULL COMMENT '模块 A 核查处置结论（回传模块 E 附入原工单）',
  `resolved_at` DATETIME(3) NULL COMMENT '处置完成并回传回执时间（UTC）',
  `version` BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '乐观锁版本号',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_handover_id` (`handover_id`),
  UNIQUE KEY `uk_ticket_no` (`ticket_no`),
  KEY `idx_status_created` (`status`, `created_at` DESC),
  KEY `idx_room_date_period` (`room_id`, `target_date`, `period_pair`),
  CONSTRAINT `fk_handover_room` FOREIGN KEY (`room_id`) REFERENCES `classroom` (`room_id`),
  CONSTRAINT `chk_handover_status` CHECK (`status` IN ('RECEIVED', 'INVESTIGATING', 'CORRECTED', 'CLOSED_NO_CHANGE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D6-公告错误人工移交与签收回执表（承接模块E核实公告错误线索 FR-E-004/TC-E-008，无跨库物理外键）';

-- 2. 初始化系统默认基线开放规则（生产必需基线配置，非演示数据）
INSERT INTO `opening_rule` (
  `rule_version`,
  `version_seq`,
  `base_version`,
  `is_current`,
  `review_timeout_minutes`,
  `prefetch_hour_local`,
  `slot_mapping_json`,
  `validity_policy_json`,
  `disable_policy_json`,
  `change_reason`,
  `effective_at`,
  `created_by`
) VALUES (
  'RULE-2026-V1.0',
  1,
  NULL,
  1,
  60,
  21,
  JSON_OBJECT(
    'timezone', 'Asia/Shanghai',
    'doubleSlots', JSON_OBJECT(
      '1-2', JSON_OBJECT('slots', JSON_ARRAY('S1', 'S2'), 'start', '08:00', 'end', '09:50'),
      '3-4', JSON_OBJECT('slots', JSON_ARRAY('S3', 'S4'), 'start', '10:10', 'end', '12:00'),
      '5-6', JSON_OBJECT('slots', JSON_ARRAY('S5', 'S6'), 'start', '14:00', 'end', '15:50'),
      '7-8', JSON_OBJECT('slots', JSON_ARRAY('S7', 'S8'), 'start', '16:10', 'end', '18:00'),
      '9-10', JSON_OBJECT('slots', JSON_ARRAY('S9', 'S10'), 'start', '19:00', 'end', '20:50')
    )
  ),
  JSON_OBJECT(
    'requireManualVerification', TRUE,
    'reuseExtendsValidity', FALSE,
    'allowZeroEmptyWithdrawal', TRUE,
    'expireAtSlotEnd', TRUE
  ),
  JSON_OBJECT(
    'priorityOrder', JSON_ARRAY('BUILDING_DISABLED', 'ROOM_DISABLED', 'TEMP_CLOSED', 'SOURCE_UNAVAILABLE', 'NO_OR_EXPIRED_NOTICE', 'NOT_LISTED'),
    'reEvaluateOnRestore', TRUE
  ),
  '初始化平台默认开放规则基线（SRS V4.5）',
  '2026-12-15 00:00:00.000',
  'SYSTEM_INIT'
);
