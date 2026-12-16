-- campus_governance only; Flyway target schema pre-created by administrator.

-- UTC connection; MySQL 8.0.17+ (enforced CHECK). Review before shared deployment.

CREATE TABLE seat_restriction (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部主键',
  room_id VARCHAR(64) NOT NULL COMMENT '教室',
  layout_version INT UNSIGNED NOT NULL COMMENT '布局版本',
  pos_id VARCHAR(64) NOT NULL COMMENT '内部位置',
  restricted BOOLEAN NOT NULL DEFAULT 0 COMMENT '是否暂停推荐',
  active_case_count INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '生效故障数量',
  reason TEXT NULL COMMENT '当前限制原因',
  last_ticket_no VARCHAR(64) NULL COMMENT '最近触发变更工单',
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  version BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '对象版本，每次有效更新递增',
  PRIMARY KEY (id),
  UNIQUE KEY uk_seat (room_id, layout_version, pos_id),
  KEY idx_room_restricted (room_id, restricted, layout_version),
  FOREIGN KEY (last_ticket_no) REFERENCES feedback_ticket(ticket_no),
  CHECK (layout_version > 0),
  CHECK (restricted IN (0,1)),
  CHECK (restricted = (active_case_count > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE seat_restriction_case (
  condition_id VARCHAR(64) NOT NULL COMMENT '故障条件唯一编号',
  ticket_no VARCHAR(64) NOT NULL COMMENT '来源工单',
  room_id VARCHAR(64) NOT NULL COMMENT '教室',
  layout_version INT UNSIGNED NOT NULL COMMENT '布局版本',
  pos_id VARCHAR(64) NOT NULL COMMENT '内部位置',
  fault_type VARCHAR(32) NOT NULL COMMENT '核实故障类别（配置扩展）',
  reason TEXT NOT NULL COMMENT '限制原因',
  restricted BOOLEAN NOT NULL DEFAULT 1 COMMENT '该故障仍生效',
  verifier_id VARCHAR(64) NOT NULL COMMENT '核实人',
  verified_at DATETIME(3) NOT NULL COMMENT '生效时间',
  repair_confirmed_by VARCHAR(64) NULL COMMENT '修复确认主体',
  repaired_at DATETIME(3) NULL COMMENT '修复确认时间',
  version BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '乐观锁',
  PRIMARY KEY (condition_id),
  KEY idx_case_seat (room_id, layout_version, pos_id, restricted),
  KEY idx_case_ticket (ticket_no),
  KEY idx_case_history (room_id, verified_at, repaired_at),
  FOREIGN KEY (ticket_no) REFERENCES feedback_ticket(ticket_no),
  FOREIGN KEY (room_id, layout_version, pos_id) REFERENCES seat_restriction(room_id, layout_version, pos_id),
  CHECK (restricted IN (0,1)),
  CHECK ((restricted = 1 AND repaired_at IS NULL AND repair_confirmed_by IS NULL) OR (restricted = 0 AND repaired_at IS NOT NULL AND repair_confirmed_by IS NOT NULL AND repaired_at >= verified_at))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
