-- 模块 E V0.2 增量评审迁移（R07/R08/R11）
-- 原 V20261215_001..006 与 V20261216_007 保持不变；新增限制快照水位表与移交期望版本列。
SET SESSION time_zone = '+00:00';

CREATE TABLE restriction_snapshot_state (
    room_id           VARCHAR(64)  NOT NULL COMMENT '教室标识',
    layout_version    INT UNSIGNED NOT NULL COMMENT '布局版本',
    snapshot_version  BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '教室+布局完整限制快照单调水位',
    updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近变更时间 UTC',
    PRIMARY KEY (room_id, layout_version),
    CONSTRAINT ck_snap_room CHECK (CHAR_LENGTH(TRIM(room_id)) > 0),
    CONSTRAINT ck_snap_layout CHECK (layout_version > 0),
    CONSTRAINT ck_snap_version CHECK (snapshot_version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='E 限制快照水位（R07）：每次限制变更同事务递增，IF-E-03 返回，事件载荷携带';

ALTER TABLE ticket_transfer
  ADD COLUMN expected_ticket_version BIGINT UNSIGNED NOT NULL DEFAULT 1
    COMMENT '移交时 E 工单期望版本（R08，用于回执校验与人工对账）' AFTER version;
