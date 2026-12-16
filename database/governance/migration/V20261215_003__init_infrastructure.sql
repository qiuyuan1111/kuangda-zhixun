-- campus_governance only; Flyway target schema pre-created by administrator.

-- UTC connection; MySQL 8.0.17+ (enforced CHECK). Review before shared deployment.

CREATE TABLE outbox_event (
  event_id CHAR(36) NOT NULL COMMENT '事件 UUID',
  event_type VARCHAR(64) NOT NULL COMMENT '事件类型',
  aggregate_key VARCHAR(255) NOT NULL COMMENT '对象业务键，规范编码',
  aggregate_version BIGINT UNSIGNED NOT NULL COMMENT '对象递增版本',
  topic VARCHAR(128) NOT NULL COMMENT '拟定 Kafka Topic',
  payload JSON NOT NULL COMMENT '事件载荷',
  status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT '投递状态',
  retry_count INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '重试次数',
  next_retry_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '可重试时间',
  lease_until DATETIME(3) NULL COMMENT '领取租约截止',
  lease_token CHAR(36) NULL COMMENT '领取令牌，防止过期 worker 写回',
  last_error TEXT NULL COMMENT '脱敏错误',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '事件落库时间',
  published_at DATETIME(3) NULL COMMENT 'Broker 确认时间',
  trace_id CHAR(36) NOT NULL COMMENT '链路标识',
  PRIMARY KEY (event_id),
  UNIQUE KEY uk_outbox_version (event_type, aggregate_key, aggregate_version),
  KEY idx_outbox_due (status, next_retry_at),
  KEY idx_outbox_lease (status, lease_until),
  CHECK (status IN ('PENDING','SENDING','PUBLISHED','FAILED')),
  CHECK (status <> 'PUBLISHED' OR published_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE inbox_event (
  consumer_group VARCHAR(128) NOT NULL COMMENT 'E 的逻辑消费组',
  source_module VARCHAR(16) NOT NULL COMMENT '事件来源服务',
  event_id VARCHAR(128) NOT NULL COMMENT '上游事件唯一标识',
  event_type VARCHAR(64) NOT NULL COMMENT '类型',
  aggregate_key VARCHAR(255) NOT NULL COMMENT '对象业务键',
  aggregate_version BIGINT UNSIGNED NOT NULL COMMENT '对象版本',
  occurred_at DATETIME(3) NOT NULL COMMENT '上游业务时间',
  processed_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '处理完成时间',
  PRIMARY KEY (consumer_group, source_module, event_id),
  KEY idx_inbox_object (consumer_group, source_module, event_type, aggregate_key, aggregate_version, occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE idempotency_record (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部主键',
  caller_id VARCHAR(64) NOT NULL COMMENT '认证主体',
  operation VARCHAR(128) NOT NULL COMMENT '规范化接口操作标识',
  idempotency_key VARCHAR(128) NOT NULL COMMENT '调用方幂等键',
  request_hash CHAR(64) NOT NULL COMMENT '规范化请求 SHA-256',
  response_data JSON NULL COMMENT '成功响应的业务结果',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  expires_at DATETIME(3) NULL COMMENT '允许清理时间，未评审前不清理',
  PRIMARY KEY (id),
  UNIQUE KEY uk_idempotency (caller_id, operation, idempotency_key),
  KEY idx_idem_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
