-- campus_governance only; Flyway target schema pre-created by administrator.

-- UTC connection; MySQL 8.0.17+ (enforced CHECK). Review before shared deployment.

CREATE TABLE health_event (
  event_id VARCHAR(64) NOT NULL COMMENT 'E 诊断事件编号',
  source_module VARCHAR(16) NOT NULL COMMENT '来源 A/B/E',
  health_type VARCHAR(32) NOT NULL COMMENT '规范化异常类型',
  scope_key VARCHAR(255) NOT NULL COMMENT '规范化作用域键',
  scope JSON NOT NULL COMMENT '作用域详细信息',
  room_id VARCHAR(64) NULL COMMENT '关联教室（如适用）',
  severity VARCHAR(16) NOT NULL COMMENT '严重度，配置定义',
  status VARCHAR(32) NOT NULL DEFAULT 'OPEN' COMMENT '当前状态',
  occurred_at DATETIME(3) NOT NULL COMMENT '异常发生时间',
  detected_at DATETIME(3) NOT NULL COMMENT 'E 检出时间',
  last_valid_at DATETIME(3) NULL COMMENT '最后有效数据时间',
  recovered_at DATETIME(3) NULL COMMENT '恢复时间',
  trace_id CHAR(36) NOT NULL COMMENT '链路标识',
  version BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '乐观锁',
  active_scope_key VARCHAR(255) GENERATED ALWAYS AS (CASE WHEN status = 'OPEN' THEN scope_key ELSE NULL END) STORED COMMENT '生成列，用于约束同范围活动事件',
  PRIMARY KEY (event_id),
  UNIQUE KEY uk_health_open (source_module, health_type, active_scope_key),
  KEY idx_health_type_status (health_type, status, occurred_at),
  KEY idx_health_scope (scope_key, status),
  CHECK (source_module IN ('A','B','E')),
  CHECK (status IN ('OPEN','RECOVERED')),
  CHECK ((status = 'OPEN' AND recovered_at IS NULL) OR (status = 'RECOVERED' AND recovered_at IS NOT NULL AND recovered_at >= occurred_at))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE health_event_log (
  log_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '历史编号',
  event_id VARCHAR(64) NOT NULL COMMENT '健康事件号',
  action VARCHAR(32) NOT NULL COMMENT '发生、恢复或处置',
  operator_id VARCHAR(64) NOT NULL COMMENT '系统或操作主体',
  evidence JSON NOT NULL COMMENT '诊断证据及规则版本',
  before_status VARCHAR(32) NULL COMMENT '变更前状态',
  after_status VARCHAR(32) NOT NULL COMMENT '变更后状态',
  occurred_at DATETIME(3) NOT NULL COMMENT '记录的业务时间',
  trace_id CHAR(36) NOT NULL COMMENT '链路标识',
  PRIMARY KEY (log_id),
  KEY idx_health_log_time (event_id, occurred_at),
  FOREIGN KEY (event_id) REFERENCES health_event(event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
