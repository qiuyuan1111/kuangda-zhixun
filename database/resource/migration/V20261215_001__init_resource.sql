-- ============================================================================
-- Flyway Versioned Migration: V20261215_001__init_resource.sql
-- Logical Database : campus_resource (Module A - 教室资源与空闲公告管理)
-- Baseline         : SRS V4.5 (2026-12-06) & DB-STD V0.1 (2026-12-15)
-- Engine / Charset : MySQL 8.0+, InnoDB, utf8mb4, UTC DATETIME(3)
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+00:00';

-- ============================================================================
-- 1. D1：教学楼与教室基础资源库
-- ============================================================================

CREATE TABLE `building` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `building_id` VARCHAR(16) NOT NULL COMMENT '楼栋唯一业务标识（宿舍/食堂/教学楼统一编号，如 B1~B5、DORM-MEI、CAN-01）',
  `building_name` VARCHAR(64) NOT NULL COMMENT '楼栋标准名称（供 IF-A-12 输出及 C 调用高德地理编码）',
  `academic_building_code` VARCHAR(32) NULL COMMENT '教务系统对应楼号简称（仅 TEACHING 使用，如 博1/博2）',
  `building_type` VARCHAR(16) NOT NULL COMMENT '楼栋类型：DORM/CANTEEN/TEACHING（SRS §3.4.2，不含坐标与层数）',
  `campus` VARCHAR(32) NOT NULL DEFAULT '南湖校区' COMMENT '所属校区',
  `enabled` BOOLEAN NOT NULL DEFAULT 1 COMMENT '教学楼启用状态（1=启用，0=停用；停用后全楼教室不可用 IF-A-08）',
  `version` BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '乐观锁与状态版本号（每次变更递增，返回于 IF-A-08）',
  `effective_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '当前启停状态生效时间（UTC）',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_building_id` (`building_id`),
  UNIQUE KEY `uk_academic_building_code` (`campus`, `academic_building_code`),
  KEY `idx_enabled_type` (`enabled`, `building_type`, `building_id`),
  CONSTRAINT `chk_building_type` CHECK (`building_type` IN ('DORM', 'CANTEEN', 'TEACHING')),
  CONSTRAINT `chk_building_enabled` CHECK (`enabled` IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D1-楼栋基础台账表（维护楼栋编号/名称/类型与启停；坐标与总层数由模块C管理，本表不设）';

CREATE TABLE `classroom` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `room_id` VARCHAR(64) NOT NULL COMMENT '教室唯一业务标识（全系统公共键，如 B2-A302）',
  `building_id` VARCHAR(16) NOT NULL COMMENT '所属楼栋唯一标识（关联 building.building_id）',
  `floor_no` SMALLINT NOT NULL COMMENT '教室所在楼层号（由 A 维护，如 1~5，区别于楼栋总层数 floorCount）',
  `room_no` VARCHAR(32) NOT NULL COMMENT '楼内房间号（如 A302，同教学楼内唯一 FR-A-002）',
  `academic_venue_name` VARCHAR(64) NOT NULL COMMENT '教务系统“场地名称”（如 博2-A302，用于导入唯一匹配 BR-A-008）',
  `venue_category` VARCHAR(32) NOT NULL DEFAULT '公用多媒体' COMMENT '场地类别（对应教务筛选条件，界定清单覆盖范围 FR-A-002/BR-A-015）',
  `current_layout_version` INT UNSIGNED NULL COMMENT '当前已发布座位布局版本号（未建布局时为 NULL）',
  `enabled` BOOLEAN NOT NULL DEFAULT 1 COMMENT '教室启用状态（1=启用，0=停用 IF-A-09）',
  `temporarily_closed` BOOLEAN NOT NULL DEFAULT 0 COMMENT '临时关闭标记（1=已临时关闭，最高优先覆盖公告 IF-A-09）',
  `close_reason` VARCHAR(255) NULL COMMENT '临时关闭原因说明（解除关闭时清空或留痕于审计表）',
  `version` BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '乐观锁与状态版本号（返回于 IF-A-09）',
  `effective_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '当前状态生效时间（UTC）',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_room_id` (`room_id`),
  UNIQUE KEY `uk_building_room_no` (`building_id`, `room_no`),
  UNIQUE KEY `uk_scope_academic_venue` (`building_id`, `venue_category`, `academic_venue_name`),
  KEY `idx_scope_state` (`building_id`, `venue_category`, `enabled`, `temporarily_closed`),
  CONSTRAINT `fk_classroom_building` FOREIGN KEY (`building_id`) REFERENCES `building` (`building_id`),
  CONSTRAINT `chk_classroom_enabled` CHECK (`enabled` IN (0, 1)),
  CONSTRAINT `chk_classroom_temp_closed` CHECK (`temporarily_closed` IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D1-教室基础台账与启停临关表（同楼宇房间号唯一；与教务总座位数解耦）';

-- ============================================================================
-- 2. D2：无编号座位布局与版本库
-- ============================================================================

CREATE TABLE `seat_layout` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `room_id` VARCHAR(64) NOT NULL COMMENT '所属教室业务标识',
  `layout_version` INT UNSIGNED NOT NULL COMMENT '布局版本号（同一教室从 1 起严格递增，历史版不可覆盖 BR-A-011）',
  `capacity` INT UNSIGNED NOT NULL COMMENT '已发布布局座位容量（与 seat_position 实际座位数一致，独立于教务座位数 BR-A-016）',
  `grid_rows` SMALLINT UNSIGNED NOT NULL COMMENT '布局平面总行数',
  `grid_cols` SMALLINT UNSIGNED NOT NULL COMMENT '布局平面总列数',
  `status` VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT '布局版本状态：DRAFT/PUBLISHED/ARCHIVED',
  `change_summary` VARCHAR(255) NULL COMMENT '结构变更说明（供 B/D/E 接收 layout.changed 后核对重映射）',
  `published_by` VARCHAR(64) NULL COMMENT '发布操作人标识',
  `published_at` DATETIME(3) NULL COMMENT '正式发布时间（UTC）',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_room_layout_version` (`room_id`, `layout_version`),
  KEY `idx_room_status` (`room_id`, `status`, `layout_version` DESC),
  CONSTRAINT `fk_layout_classroom` FOREIGN KEY (`room_id`) REFERENCES `classroom` (`room_id`),
  CONSTRAINT `chk_layout_version_pos` CHECK (`layout_version` >= 1),
  CONSTRAINT `chk_layout_capacity_pos` CHECK (`capacity` >= 1),
  CONSTRAINT `chk_layout_status` CHECK (`status` IN ('DRAFT', 'PUBLISHED', 'ARCHIVED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D2-教室无编号座位布局版本主表（保留所有历史版本供 B/D/E 跨版本追溯）';

CREATE TABLE `seat_position` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `room_id` VARCHAR(64) NOT NULL COMMENT '所属教室业务标识',
  `layout_version` INT UNSIGNED NOT NULL COMMENT '所属布局版本号',
  `pos_id` VARCHAR(64) NOT NULL COMMENT '内部位置唯一标识（同布局版本内唯一；学生端严禁暴露 SYS-BR-03）',
  `row_no` SMALLINT UNSIGNED NOT NULL COMMENT '逻辑行号（映射 API 字段 row，从 1 起）',
  `col_no` SMALLINT UNSIGNED NOT NULL COMMENT '逻辑列号（映射 API 字段 col，从 1 起）',
  `coord_x` DECIMAL(8,4) NOT NULL COMMENT '平面 X 相对坐标（映射 API 字段 x）',
  `coord_y` DECIMAL(8,4) NOT NULL COMMENT '平面 Y 相对坐标（映射 API 字段 y）',
  `prev_pos_id` VARCHAR(64) NULL COMMENT '上一布局版本对应的 pos_id（新增或不可映射位为 NULL，供 B/D/E 重映射）',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_seat_triple` (`room_id`, `layout_version`, `pos_id`),
  UNIQUE KEY `uk_seat_grid_pos` (`room_id`, `layout_version`, `row_no`, `col_no`),
  CONSTRAINT `fk_seat_position_layout`
    FOREIGN KEY (`room_id`, `layout_version`) REFERENCES `seat_layout` (`room_id`, `layout_version`),
  CONSTRAINT `chk_seat_row_col_pos` CHECK (`row_no` >= 1 AND `col_no` >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D2-无编号座位坐标明细表（三元组 room_id/layout_version/pos_id 全局对齐 B/D/E）';

-- ============================================================================
-- 3. D5：开放规则与校历映射库（置于 D3/D4 之前以便规则版本逻辑参照）
-- ============================================================================

CREATE TABLE `opening_rule` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `rule_version` VARCHAR(24) NOT NULL COMMENT '开放规则版本号（如 RULE-2026-V1.0，对外暴露于 IF-A-11/IF-A-02）',
  `version_seq` INT UNSIGNED NOT NULL COMMENT '规则严格递增序号（用于确定现行版本与并发冲突检测）',
  `base_version` VARCHAR(24) NULL COMMENT '本次修改基于的前序规则版本号（首版为 NULL）',
  `is_current` BOOLEAN NOT NULL DEFAULT 0 COMMENT '是否当前生效规则版（1=当前生效，0=历史版本）',
  `review_timeout_minutes` SMALLINT UNSIGNED NOT NULL DEFAULT 60 COMMENT '待审清单核验时限（分钟，默认 60 分钟 BR-A-021）',
  `prefetch_hour_local` TINYINT UNSIGNED NOT NULL DEFAULT 21 COMMENT '前晚预取次日清单小时（北京时间，默认 21 时）',
  `slot_mapping_json` JSON NOT NULL COMMENT '单节 S1~S12 与双节段 1-2~9-10 映射及起止时刻配置',
  `validity_policy_json` JSON NOT NULL COMMENT '公告有效期、跨日失效与复用不延有效期规则配置',
  `disable_policy_json` JSON NOT NULL COMMENT '教学楼/教室停用与临时关闭短路优先级规则配置',
  `change_reason` VARCHAR(512) NOT NULL COMMENT '版本修改原因（IF-A-11 必传）',
  `effective_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '规则生效时间（UTC）',
  `created_by` VARCHAR(64) NOT NULL COMMENT '发布管理员标识',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rule_version` (`rule_version`),
  UNIQUE KEY `uk_rule_version_seq` (`version_seq`),
  KEY `idx_rule_current` (`is_current`, `version_seq` DESC),
  CONSTRAINT `chk_rule_is_current` CHECK (`is_current` IN (0, 1)),
  CONSTRAINT `chk_rule_timeout_pos` CHECK (`review_timeout_minutes` >= 5 AND `review_timeout_minutes` <= 1440),
  CONSTRAINT `chk_rule_prefetch_hour` CHECK (`prefetch_hour_local` <= 23)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D5-开放规则版本库（只增留痕，支持 IF-A-11 读取当前或历史版本与 baseVersion 乐观锁）';

CREATE TABLE `academic_calendar` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `calendar_date` DATE NOT NULL COMMENT '公历业务日期（按校园当地时区 Asia/Shanghai 解释）',
  `term_code` VARCHAR(32) NOT NULL COMMENT '学年学期编码（如 2026-2027-1）',
  `academic_week` TINYINT UNSIGNED NOT NULL COMMENT '教学周次（从 1 起）',
  `weekday` TINYINT UNSIGNED NOT NULL COMMENT '教学星期（1=周一 … 7=周日）',
  `day_type` VARCHAR(16) NOT NULL DEFAULT 'TEACHING_DAY' COMMENT '日期类型：TEACHING_DAY/WEEKEND/HOLIDAY/EXAM_DAY/MAKEUP_DAY',
  `collection_enabled` BOOLEAN NOT NULL DEFAULT 1 COMMENT '当日是否执行 14 轮教务定时采集',
  `remark` VARCHAR(128) NULL COMMENT '校历备注（如调休、考试周说明）',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_calendar_date` (`calendar_date`),
  UNIQUE KEY `uk_term_week_weekday` (`term_code`, `academic_week`, `weekday`),
  KEY `idx_term_date` (`term_code`, `calendar_date`),
  CONSTRAINT `chk_cal_weekday` CHECK (`weekday` BETWEEN 1 AND 7),
  CONSTRAINT `chk_cal_week` CHECK (`academic_week` >= 1),
  CONSTRAINT `chk_cal_day_type` CHECK (`day_type` IN ('TEACHING_DAY', 'WEEKEND', 'HOLIDAY', 'EXAM_DAY', 'MAKEUP_DAY')),
  CONSTRAINT `chk_cal_collection_enabled` CHECK (`collection_enabled` IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D5-校历映射表（支撑 FR-A-014 教务查询学年学期/周次/星期自动映射与日期校验）';

-- ============================================================================
-- 4. D3：采集任务与原件副本库
-- ============================================================================

CREATE TABLE `collection_task` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `task_id` VARCHAR(36) NOT NULL COMMENT '全局唯一采集任务号（筛选前登记 BR-A-017）',
  `round_id` VARCHAR(32) NOT NULL COMMENT '采集轮次号（每日 14 轮如 20261206-0800 / 20261206-2100-NEXT / MANUAL-*）',
  `trigger_mode` VARCHAR(16) NOT NULL COMMENT '触发方式：SCHEDULED/MANUAL_TRIGGER/MANUAL_UPLOAD',
  `source_type` VARCHAR(24) NOT NULL COMMENT '数据来源：ACADEMIC_EXCEL/WECHAT_IMAGE',
  `target_date` DATE NOT NULL COMMENT '目标业务日期（校园当地时区）',
  `term_code` VARCHAR(32) NOT NULL COMMENT '教务筛选学年学期',
  `academic_week` TINYINT UNSIGNED NOT NULL COMMENT '教务筛选教学周次',
  `weekday` TINYINT UNSIGNED NOT NULL COMMENT '教务筛选教学星期（1~7）',
  `campus` VARCHAR(32) NOT NULL DEFAULT '南湖校区' COMMENT '查询校区',
  `building_id` VARCHAR(16) NOT NULL COMMENT '目标教学楼标识',
  `venue_category` VARCHAR(32) NOT NULL DEFAULT '公用多媒体' COMMENT '目标场地类别',
  `period_pair` VARCHAR(16) NOT NULL COMMENT '目标双节段（1-2/3-4/5-6/7-8/9-10 或公众号时段）',
  `stage` VARCHAR(24) NOT NULL DEFAULT 'REGISTERED' COMMENT '双阶段状态：REGISTERED/FETCHING/FETCH_RETRYING/FETCH_FAILED/UPLOADING/UPLOAD_FAILED/UPLOADED/PARSED',
  `fetch_attempt_count` TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '取数尝试次数（首次+最多复查1次，BR-A-017）',
  `upload_attempt_count` SMALLINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '上传尝试次数（断点续传递增，BR-A-020）',
  `expected_row_count` INT UNSIGNED NULL COMMENT '教务页面结果总条数（用于全量分页校验 BR-A-019）',
  `actual_row_count` INT UNSIGNED NULL COMMENT '导出 Excel 明细实际行数',
  `row_count_verified` BOOLEAN NULL COMMENT '页面总条数与 Excel 明细行数核对是否通过',
  `captured_at` DATETIME(3) NULL COMMENT '教务实际取数时间或公众号原发布时间（UTC）',
  `upload_idempotency_key` VARCHAR(64) NULL COMMENT '持久化上传幂等键（支撑 BR-A-020 重启就地续传）',
  `fallback_handled` BOOLEAN NOT NULL DEFAULT 0 COMMENT '取数最终失败兜底是否已幂等处理（TC-A-018）',
  `fallback_strategy` VARCHAR(24) NOT NULL DEFAULT 'NONE' COMMENT '兜底策略：NONE/REUSED_HISTORY/SOURCE_UNAVAILABLE',
  `last_error_code` VARCHAR(32) NULL COMMENT '最近阶段错误码',
  `last_error_msg` VARCHAR(512) NULL COMMENT '最近阶段错误原因',
  `scheduled_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本轮计划启动时间（UTC，用于计算 60min 核验时限）',
  `fetch_finished_at` DATETIME(3) NULL COMMENT '取数阶段结束时间（UTC）',
  `upload_finished_at` DATETIME(3) NULL COMMENT '上传阶段结束时间（UTC）',
  `version` BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '乐观锁版本号',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_id` (`task_id`),
  UNIQUE KEY `uk_upload_idempotency_key` (`upload_idempotency_key`),
  KEY `idx_scope_date_stage` (`target_date`, `building_id`, `venue_category`, `period_pair`, `stage`, `created_at` DESC),
  KEY `idx_round_stage` (`round_id`, `stage`),
  KEY `idx_stage_updated` (`stage`, `updated_at`),
  KEY `idx_task_building` (`building_id`),
  CONSTRAINT `fk_task_building` FOREIGN KEY (`building_id`) REFERENCES `building` (`building_id`),
  CONSTRAINT `chk_task_trigger_mode` CHECK (`trigger_mode` IN ('SCHEDULED', 'MANUAL_TRIGGER', 'MANUAL_UPLOAD')),
  CONSTRAINT `chk_task_source_type` CHECK (`source_type` IN ('ACADEMIC_EXCEL', 'WECHAT_IMAGE')),
  CONSTRAINT `chk_task_stage` CHECK (`stage` IN ('REGISTERED', 'FETCHING', 'FETCH_RETRYING', 'FETCH_FAILED', 'UPLOADING', 'UPLOAD_FAILED', 'UPLOADED', 'PARSED')),
  CONSTRAINT `chk_task_weekday` CHECK (`weekday` BETWEEN 1 AND 7),
  CONSTRAINT `chk_task_fallback_handled` CHECK (`fallback_handled` IN (0, 1)),
  CONSTRAINT `chk_task_fallback_strategy` CHECK (`fallback_strategy` IN ('NONE', 'REUSED_HISTORY', 'SOURCE_UNAVAILABLE')),
  CONSTRAINT `chk_task_row_verified` CHECK (`row_count_verified` IS NULL OR `row_count_verified` IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D3-教务采集与人工补传任务台账（严格分离取数与上传阶段，支撑断点续传与失败复查兜底）';

-- ============================================================================
-- 5. D4：公告清单、明细、范围状态锚点与物化覆盖表
-- ============================================================================

CREATE TABLE `notice` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `notice_id` VARCHAR(36) NOT NULL COMMENT '公告清单唯一编号（原件与带查询信息副本共用同一 notice_id）',
  `notice_version` VARCHAR(36) NULL COMMENT '正式发布版本号（仅 PUBLISHED/ARCHIVED 非空，全局唯一且不可回滚）',
  `task_id` VARCHAR(36) NOT NULL COMMENT '关联采集或补传任务号',
  `round_id` VARCHAR(32) NOT NULL COMMENT '所属采集轮次号（供 IF-A-10 按轮次审阅）',
  `source_type` VARCHAR(24) NOT NULL COMMENT '数据来源：ACADEMIC_EXCEL/WECHAT_IMAGE',
  `campus` VARCHAR(32) NOT NULL DEFAULT '南湖校区' COMMENT '覆盖校区',
  `building_id` VARCHAR(16) NOT NULL COMMENT '覆盖教学楼标识',
  `venue_category` VARCHAR(32) NOT NULL DEFAULT '公用多媒体' COMMENT '覆盖场地类别',
  `target_date` DATE NOT NULL COMMENT '公告适用业务日期（当地时区）',
  `period_pair` VARCHAR(16) NOT NULL COMMENT '公告适用双节段（1-2/3-4/5-6/7-8/9-10 或公众号时段）',
  `status` VARCHAR(24) NOT NULL DEFAULT 'PENDING_REVIEW' COMMENT '审核生命周期：PENDING_REVIEW/PUBLISHED/REJECTED/ARCHIVED',
  `review_version` INT UNSIGNED NOT NULL DEFAULT 1 COMMENT '草稿乐观锁版本号（从 1 起，每次 PATCH 行修正递增 IF-A-10）',
  `compared_notice_version` VARCHAR(36) NULL COMMENT '管理员核验时所见同范围现行发布版本号（无现行版为 NULL）',
  `base_version` VARCHAR(36) NULL COMMENT '同 capturedAt 更正时声明匹配的现行基准版本号（BR-A-006）',
  `is_zero_empty_list` BOOLEAN NOT NULL DEFAULT 0 COMMENT '合法 0 间空表标记（1=仅表头合法空表，发布仅撤下本范围开放记录 BR-A-013）',
  `total_row_count` INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '解析明细总行数',
  `unresolved_error_count` INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '当前未解决错误行数（>0 时 CONFIRM 返回 40001）',
  `capacity_diff_count` INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '教务座位数与已发布布局容量不一致行数（仅提示不阻断 BR-A-016）',
  `diff_summary_json` JSON NULL COMMENT '相对现行发布版的差异摘要（新增/撤下/座位数变化/变为0间）',
  `captured_at` DATETIME(3) NOT NULL COMMENT '原始取数时间或公众号原发布时间（UTC，防旧覆盖核心时间水位 BR-A-006）',
  `valid_from` DATETIME(3) NOT NULL COMMENT '公告有效期起始时间（UTC）',
  `valid_to` DATETIME(3) NOT NULL COMMENT '公告有效期截止时间（UTC，复用历史不延长）',
  `review_due_at` DATETIME(3) NOT NULL COMMENT '核验截止时间（UTC，默认计划启动+60分钟，逾期提醒不自动发 BR-A-021）',
  `overdue_notified` BOOLEAN NOT NULL DEFAULT 0 COMMENT '是否已发送核验逾期提醒',
  `reviewed_by` VARCHAR(64) NULL COMMENT '核验确认或驳回管理员标识',
  `reviewed_at` DATETIME(3) NULL COMMENT '终审时间（UTC）',
  `review_remark` VARCHAR(512) NULL COMMENT '核验或驳回备注',
  `content_sha256` CHAR(64) NOT NULL COMMENT '有效明细规范化内容摘要（支持同范围同时间同内容复用现行版 BR-A-006）',
  `rule_version` VARCHAR(24) NOT NULL COMMENT '解析与有效期计算采用的开放规则版本',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notice_id` (`notice_id`),
  UNIQUE KEY `uk_notice_version` (`notice_version`),
  KEY `idx_scope_status_cap` (`target_date`, `period_pair`, `building_id`, `venue_category`, `status`, `captured_at` DESC),
  KEY `idx_status_round_date` (`status`, `round_id`, `target_date`, `review_due_at`),
  KEY `idx_status_overdue` (`status`, `overdue_notified`, `review_due_at`),
  KEY `idx_task_id` (`task_id`),
  KEY `idx_notice_building` (`building_id`),
  KEY `idx_notice_rule` (`rule_version`),
  CONSTRAINT `fk_notice_task` FOREIGN KEY (`task_id`) REFERENCES `collection_task` (`task_id`),
  CONSTRAINT `fk_notice_building` FOREIGN KEY (`building_id`) REFERENCES `building` (`building_id`),
  CONSTRAINT `fk_notice_rule_version` FOREIGN KEY (`rule_version`) REFERENCES `opening_rule` (`rule_version`),
  CONSTRAINT `chk_notice_source_type` CHECK (`source_type` IN ('ACADEMIC_EXCEL', 'WECHAT_IMAGE')),
  CONSTRAINT `chk_notice_status` CHECK (`status` IN ('PENDING_REVIEW', 'PUBLISHED', 'REJECTED', 'ARCHIVED')),
  CONSTRAINT `chk_notice_review_ver` CHECK (`review_version` >= 1),
  CONSTRAINT `chk_notice_zero_empty` CHECK (`is_zero_empty_list` IN (0, 1)),
  CONSTRAINT `chk_notice_overdue` CHECK (`overdue_notified` IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D4-公告清单与版本主表（乐观锁审核、合法0间空表、保留历史旧版不覆盖）';

CREATE TABLE `source_file` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `file_id` VARCHAR(36) NOT NULL COMMENT '归档文件唯一标识',
  `task_id` VARCHAR(36) NOT NULL COMMENT '所属采集或补传任务号',
  `notice_id` VARCHAR(36) NULL COMMENT '关联公告清单编号（教务原件与带查询信息副本共用同一 notice_id FR-A-004）',
  `file_role` VARCHAR(32) NOT NULL COMMENT '文件角色：ACADEMIC_ORIGINAL/ACADEMIC_ANNOTATED_COPY/WECHAT_ORIGINAL_IMAGE',
  `obs_bucket` VARCHAR(64) NOT NULL COMMENT '华为云 OBS 桶名（库内只存对象标识与元数据，不存二进制 DB-STD §2.1）',
  `obs_object_key` VARCHAR(512) NOT NULL COMMENT 'OBS 对象路径键',
  `original_filename` VARCHAR(255) NOT NULL COMMENT '文件名（副本按 日期_楼栋_双节段_类别_任务号.xlsx 命名 BR-A-018）',
  `content_type` VARCHAR(128) NOT NULL COMMENT 'MIME 类型',
  `file_size_bytes` BIGINT UNSIGNED NOT NULL COMMENT '文件字节大小',
  `sha256_checksum` CHAR(64) NOT NULL COMMENT '文件 SHA-256 校验和（完整性核验与防篡改）',
  `query_info_meta` JSON NULL COMMENT '副本“查询信息”工作表结构化元数据快照',
  `access_policy` VARCHAR(32) NOT NULL DEFAULT 'ADMIN_ONLY' COMMENT '访问控制级别（ADMIN_ONLY/INTERNAL_SERVICE）',
  `uploaded_by` VARCHAR(64) NOT NULL COMMENT '上传主体标识（采集服务或资源管理员）',
  `upload_mode` VARCHAR(16) NOT NULL COMMENT '上传方式：AUTO_COLLECT/MANUAL_REUPLOAD/MANUAL_WECHAT',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '归档时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_file_id` (`file_id`),
  UNIQUE KEY `uk_task_file_role` (`task_id`, `file_role`),
  KEY `idx_notice_role` (`notice_id`, `file_role`),
  KEY `idx_sha256` (`sha256_checksum`),
  CONSTRAINT `fk_source_file_task` FOREIGN KEY (`task_id`) REFERENCES `collection_task` (`task_id`),
  CONSTRAINT `fk_source_file_notice` FOREIGN KEY (`notice_id`) REFERENCES `notice` (`notice_id`),
  CONSTRAINT `chk_sf_file_role` CHECK (`file_role` IN ('ACADEMIC_ORIGINAL', 'ACADEMIC_ANNOTATED_COPY', 'WECHAT_ORIGINAL_IMAGE')),
  CONSTRAINT `chk_sf_upload_mode` CHECK (`upload_mode` IN ('AUTO_COLLECT', 'MANUAL_REUPLOAD', 'MANUAL_WECHAT')),
  CONSTRAINT `chk_sf_access_policy` CHECK (`access_policy` IN ('ADMIN_ONLY', 'INTERNAL_SERVICE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D3-双件原件/副本及公众号原图 OBS 归档元数据表（严禁按下载顺序推测归属）';

CREATE TABLE `notice_detail` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `row_id` VARCHAR(36) NOT NULL COMMENT '明细行唯一标识（供 IF-A-10 PATCH /{noticeId}/rows/{rowId} 定位）',
  `notice_id` VARCHAR(36) NOT NULL COMMENT '所属公告清单编号',
  `row_no` INT UNSIGNED NOT NULL COMMENT '原件明细表行序号（从 1 起，不含表头及“查询信息”表）',
  `raw_venue_name` VARCHAR(128) NULL COMMENT '原件“场地名称”原始值（只读留存）',
  `raw_seat_count_text` VARCHAR(64) NULL COMMENT '原件“座位数”原始文本（只读留存）',
  `draft_venue_name` VARCHAR(128) NULL COMMENT '草稿当前场地名称（PATCH 修正后更新）',
  `matched_room_id` VARCHAR(64) NULL COMMENT '范围内唯一匹配到的平台 room_id（未匹配时为 NULL）',
  `academic_seat_count` INT UNSIGNED NULL COMMENT '解析或修正后的教务总座位数（非负整数，与布局容量分离 BR-A-016）',
  `layout_capacity_snapshot` INT UNSIGNED NULL COMMENT '校验时刻教室已发布布局容量快照（供管理员核对差异）',
  `has_capacity_diff` BOOLEAN NOT NULL DEFAULT 0 COMMENT '教务座位数与布局容量是否不一致（仅提示不阻断发布）',
  `row_status` VARCHAR(16) NOT NULL COMMENT '行校验状态：VALID/ERROR/FIXED/REMOVED',
  `error_field` VARCHAR(32) NULL COMMENT '错误字段：VENUE_NAME/SEAT_COUNT/DUPLICATE_ROOM/SCOPE_MISMATCH',
  `error_reason` VARCHAR(255) NULL COMMENT '行级错误原因说明',
  `corrected_by` VARCHAR(64) NULL COMMENT '最近修正管理员标识',
  `corrected_at` DATETIME(3) NULL COMMENT '最近修正时间（UTC）',
  `correction_reason` VARCHAR(255) NULL COMMENT '管理员修正原因（IF-A-10 必传）',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notice_row_id` (`notice_id`, `row_id`),
  UNIQUE KEY `uk_notice_row_no` (`notice_id`, `row_no`),
  KEY `idx_notice_row_status` (`notice_id`, `row_status`),
  KEY `idx_matched_room_notice` (`matched_room_id`, `notice_id`),
  CONSTRAINT `fk_detail_notice` FOREIGN KEY (`notice_id`) REFERENCES `notice` (`notice_id`),
  CONSTRAINT `fk_detail_room` FOREIGN KEY (`matched_room_id`) REFERENCES `classroom` (`room_id`),
  CONSTRAINT `chk_nd_capacity_diff` CHECK (`has_capacity_diff` IN (0, 1)),
  CONSTRAINT `chk_nd_row_status` CHECK (`row_status` IN ('VALID', 'ERROR', 'FIXED', 'REMOVED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D4-公告解析明细行表（原值只读留痕，支持错误行高亮、PATCH 修正与容量差核对）';

CREATE TABLE `notice_scope_state` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `campus` VARCHAR(32) NOT NULL DEFAULT '南湖校区' COMMENT '范围：校区',
  `building_id` VARCHAR(16) NOT NULL COMMENT '范围：楼栋标识',
  `venue_category` VARCHAR(32) NOT NULL DEFAULT '公用多媒体' COMMENT '范围：场地类别',
  `target_date` DATE NOT NULL COMMENT '范围：目标日期（当地时区）',
  `period_pair` VARCHAR(16) NOT NULL COMMENT '范围：双节段',
  `active_notice_id` VARCHAR(36) NULL COMMENT '当前生效已发布公告编号（无有效发布时为 NULL）',
  `active_notice_version` VARCHAR(36) NULL COMMENT '当前生效公告版本号（CONFIRM 原子校验 comparedNoticeVersion 的并发锁锚点）',
  `active_source_type` VARCHAR(24) NULL COMMENT '当前生效公告来源类型',
  `active_is_zero_empty` BOOLEAN NOT NULL DEFAULT 0 COMMENT '当前生效公告是否为合法 0 间空表',
  `active_captured_at` DATETIME(3) NULL COMMENT '当前生效公告原始取数/发布时间（UTC）',
  `active_valid_from` DATETIME(3) NULL COMMENT '当前生效公告有效期起（UTC）',
  `active_valid_to` DATETIME(3) NULL COMMENT '当前生效公告有效期止（UTC）',
  `source_status` VARCHAR(24) NOT NULL DEFAULT 'NO_DATA' COMMENT '范围数据源状态：NO_DATA/VALID/HISTORY_REUSED/SOURCE_UNAVAILABLE',
  `last_failed_task_id` VARCHAR(36) NULL COMMENT '最近一次确认最终失败的任务号（防晚到旧失败撤销新版 BR-A-017）',
  `last_failed_at` DATETIME(3) NULL COMMENT '最近一次确认取数最终失败时间（UTC）',
  `version` BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '范围状态递增版本号',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_scope` (`campus`, `building_id`, `venue_category`, `target_date`, `period_pair`),
  KEY `idx_date_period_source` (`target_date`, `period_pair`, `source_status`),
  KEY `idx_active_notice_id` (`active_notice_id`),
  KEY `idx_scope_building` (`building_id`),
  CONSTRAINT `fk_scope_building` FOREIGN KEY (`building_id`) REFERENCES `building` (`building_id`),
  CONSTRAINT `fk_scope_active_notice` FOREIGN KEY (`active_notice_id`) REFERENCES `notice` (`notice_id`),
  CONSTRAINT `chk_scope_zero_empty` CHECK (`active_is_zero_empty` IN (0, 1)),
  CONSTRAINT `chk_scope_source_status` CHECK (`source_status` IN ('NO_DATA', 'VALID', 'HISTORY_REUSED', 'SOURCE_UNAVAILABLE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D4-公告范围现行状态与并发锁锚点表（防首版幻读冲突、支撑 IF-A-01 unavailableScopes 与历史复用）';

CREATE TABLE `room_slot_eligibility` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `room_id` VARCHAR(64) NOT NULL COMMENT '教室业务标识',
  `target_date` DATE NOT NULL COMMENT '目标日期（当地时区）',
  `period_pair` VARCHAR(16) NOT NULL COMMENT '双节段（单节查询按所属双节段读取）',
  `listed_available` BOOLEAN NOT NULL DEFAULT 0 COMMENT '当前生效公告是否列出该教室（1=已列出，0=未列出或 0 间空表撤下）',
  `notice_id` VARCHAR(36) NOT NULL COMMENT '依据的已发布公告编号',
  `notice_version` VARCHAR(36) NOT NULL COMMENT '依据的已发布公告版本号',
  `source_type` VARCHAR(24) NOT NULL COMMENT '来源类型：ACADEMIC_EXCEL/WECHAT_IMAGE',
  `captured_at` DATETIME(3) NOT NULL COMMENT '该教室该时段最新已发布原始时间水位（UTC，BR-A-006 逐室防旧覆盖）',
  `valid_from` DATETIME(3) NOT NULL COMMENT '有效期起（UTC）',
  `valid_to` DATETIME(3) NOT NULL COMMENT '有效期止（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_room_date_period` (`room_id`, `target_date`, `period_pair`),
  KEY `idx_date_period_listed` (`target_date`, `period_pair`, `listed_available`, `room_id`),
  KEY `idx_rse_notice` (`notice_id`),
  KEY `idx_notice_version` (`notice_version`),
  CONSTRAINT `fk_rse_room` FOREIGN KEY (`room_id`) REFERENCES `classroom` (`room_id`),
  CONSTRAINT `fk_rse_notice` FOREIGN KEY (`notice_id`) REFERENCES `notice` (`notice_id`),
  CONSTRAINT `chk_rse_listed` CHECK (`listed_available` IN (0, 1)),
  CONSTRAINT `chk_rse_source_type` CHECK (`source_type` IN ('ACADEMIC_EXCEL', 'WECHAT_IMAGE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D4-教室双节段已发布覆盖物化表（保存范围全量覆盖教室含未列出与0间撤下，实现 BR-A-006 逐室防旧覆盖）';

-- ============================================================================
-- 6. D6：操作审计与健康事件只追加库
-- ============================================================================

CREATE TABLE `resource_audit_log` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `audit_id` VARCHAR(36) NOT NULL COMMENT '审计日志全局唯一标识（UUID）',
  `event_category` VARCHAR(24) NOT NULL COMMENT '审计类别：RESOURCE/LAYOUT/COLLECTION/NOTICE_REVIEW/RULE/HEALTH_ALERT/HANDOVER/SECURITY',
  `action_type` VARCHAR(48) NOT NULL COMMENT '具体操作或事件类型（如 NOTICE_CONFIRM/ROOM_CLOSE/LAYOUT_PUBLISH/RBAC_DENIED_40301）',
  `target_type` VARCHAR(24) NOT NULL COMMENT '目标对象类型：BUILDING/CLASSROOM/LAYOUT/TASK/NOTICE/RULE/SCOPE/HANDOVER',
  `target_id` VARCHAR(64) NOT NULL COMMENT '目标对象业务标识',
  `notice_id` VARCHAR(36) NULL COMMENT '关联公告清单编号（便于 FR-A-013 快速溯源）',
  `task_id` VARCHAR(36) NULL COMMENT '关联采集任务号',
  `ticket_no` VARCHAR(64) NULL COMMENT '关联模块 E 工单号（跨服务逻辑关联，无物理外键）',
  `before_snapshot` JSON NULL COMMENT '变更前状态快照（敏感信息脱敏）',
  `after_snapshot` JSON NULL COMMENT '变更后状态快照',
  `result_code` INT NOT NULL DEFAULT 0 COMMENT '业务结果码（对应 SRS §3.2.4：0/40001/40301/40901 等）',
  `operator_id` VARCHAR(64) NOT NULL COMMENT '操作者标识（管理员 ID、采集服务身份或 SYSTEM）',
  `operator_role` VARCHAR(32) NOT NULL COMMENT '操作者角色（RESOURCE_ADMIN/COLLECTOR_SVC/SYSTEM 等）',
  `trace_id` CHAR(36) NOT NULL COMMENT '全链路追踪 ID（UUID，关联网关 X-Trace-Id）',
  `client_ip` VARCHAR(45) NULL COMMENT '请求来源 IP（仅审计，不存令牌与个人敏感信息）',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '审计写入时间（UTC，Append-only 不可修改）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_audit_id` (`audit_id`),
  KEY `idx_target_time` (`target_type`, `target_id`, `created_at` DESC),
  KEY `idx_notice_time` (`notice_id`, `created_at` DESC),
  KEY `idx_task_time` (`task_id`, `created_at` DESC),
  KEY `idx_trace_id` (`trace_id`),
  KEY `idx_category_time` (`event_category`, `created_at` DESC),
  CONSTRAINT `chk_audit_category` CHECK (`event_category` IN ('RESOURCE', 'LAYOUT', 'COLLECTION', 'NOTICE_REVIEW', 'RULE', 'HEALTH_ALERT', 'HANDOVER', 'SECURITY'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='D6-模块A只追加操作审计与健康告警库（Append-only 防篡改，保障 100% 审计留痕 NFR-A-007）';

-- ============================================================================
-- 7. 公共支撑表：可靠事件发件箱 & 写操作幂等控制
-- ============================================================================

CREATE TABLE `outbox_event` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '单调递增提交序号（保障独立投递器按提交顺序投递）',
  `event_id` VARCHAR(36) NOT NULL COMMENT '事件全局唯一 UUID（消费方幂等去重键）',
  `event_type` VARCHAR(48) NOT NULL COMMENT '事件类型：layout.changed / room.eligibility.changed / health.notice',
  `schema_version` VARCHAR(16) NOT NULL DEFAULT '1.0' COMMENT '事件载荷契约版本',
  `topic_name` VARCHAR(64) NOT NULL COMMENT '目标 Kafka Topic 名称',
  `partition_key` VARCHAR(64) NOT NULL COMMENT 'Kafka 分区键（保证同教室/同范围有序投递）',
  `business_key` VARCHAR(128) NOT NULL COMMENT '业务对象或范围键（如 roomId 或 buildingId:date:periodPair）',
  `business_version` BIGINT UNSIGNED NOT NULL COMMENT '业务单调版本号（消费方拒绝乱序）',
  `payload_json` JSON NOT NULL COMMENT '事件完整 JSON 载荷（与 SRS §3.2.3 契约一致）',
  `trace_id` CHAR(36) NOT NULL COMMENT '全链路追踪 ID（UUID）',
  `occurred_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '业务事件发生时间（UTC）',
  `publish_status` VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT '投递状态：PENDING/SENT/FAILED/DEAD_LETTER',
  `retry_count` SMALLINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '失败重试次数',
  `next_retry_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '下次允许投递时间（UTC）',
  `published_at` DATETIME(3) NULL COMMENT '实际成功投递 Kafka 时间（UTC）',
  `last_error` VARCHAR(512) NULL COMMENT '最近投递失败原因',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '入箱时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_event_id` (`event_id`),
  KEY `idx_poll_status` (`publish_status`, `next_retry_at`, `id`),
  KEY `idx_biz_key_ver` (`business_key`, `business_version`),
  CONSTRAINT `chk_outbox_event_type` CHECK (`event_type` IN ('layout.changed', 'room.eligibility.changed', 'health.notice')),
  CONSTRAINT `chk_outbox_status` CHECK (`publish_status` IN ('PENDING', 'SENT', 'FAILED', 'DEAD_LETTER'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='公共支撑-事务性发件箱表（与业务写入同事务提交，可靠投递 IF-A-04/05/06 至 Kafka DB-STD §6.1）';

CREATE TABLE `idempotency_record` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部自增主键',
  `caller_id` VARCHAR(64) NOT NULL COMMENT '调用方唯一标识（管理员 ID 或采集服务身份）',
  `api_endpoint` VARCHAR(128) NOT NULL COMMENT '写接口路径与方法（如 POST:/api/v1/resource/notices）',
  `idempotency_key` VARCHAR(64) NOT NULL COMMENT '请求头 Idempotency-Key',
  `request_hash` CHAR(64) NOT NULL COMMENT '规范化请求体与附件校验和 SHA-256（同键异体返 40901）',
  `http_status` SMALLINT UNSIGNED NOT NULL COMMENT '原响应 HTTP 状态码',
  `response_code` INT NOT NULL COMMENT '原响应业务 code',
  `response_body_json` JSON NOT NULL COMMENT '原响应完整业务载荷（同键同体重试原样返回）',
  `expires_at` DATETIME(3) NOT NULL COMMENT '幂等记录过期时间（UTC）',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次成功处理时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_caller_endpoint_key` (`caller_id`, `api_endpoint`, `idempotency_key`),
  KEY `idx_expires_at` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='公共支撑-写操作幂等控制表（实现 SRS §3.2.1 同键同体返原结果、同键异体返 40901 与 BR-A-020 续传）';
