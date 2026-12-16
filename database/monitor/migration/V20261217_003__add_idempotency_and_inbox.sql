-- 模块 B V0.2 增量评审迁移（R11）
-- 原 V20261215_001 与 V20261216_002 保持不变；新增接口幂等记录与上游事件去重表。
SET SESSION time_zone = '+00:00';

CREATE TABLE idempotency_record (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部流水',
    caller_id         VARCHAR(64)     NOT NULL COMMENT '调用方身份（用户或服务身份）',
    operation_id      VARCHAR(128)    NOT NULL COMMENT '接口/操作标识（如 IF-B-05）',
    idempotency_key   VARCHAR(128)    NOT NULL COMMENT '请求幂等键',
    request_hash      BINARY(32)      NOT NULL COMMENT '规范化请求摘要 SHA-256',
    response_status   INT UNSIGNED    NULL DEFAULT NULL COMMENT '原响应 HTTP 状态',
    response_body     JSON            NULL DEFAULT NULL COMMENT '原响应体（敏感字段由业务脱敏）',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次受理时间 UTC',
    expires_at        DATETIME(3)     NOT NULL COMMENT '幂等记录保留到期时间 UTC',
    PRIMARY KEY (id),
    UNIQUE KEY uk_b_idempotency (caller_id, operation_id, idempotency_key),
    KEY idx_b_idempotency_expires (expires_at),
    CONSTRAINT ck_b_idem_fields CHECK (
        CHAR_LENGTH(TRIM(caller_id)) > 0 AND CHAR_LENGTH(TRIM(operation_id)) > 0
        AND CHAR_LENGTH(TRIM(idempotency_key)) > 0),
    CONSTRAINT ck_b_idem_expiry CHECK (expires_at > created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='B 接口幂等记录（同键同摘要返回原结果，异摘要 40901）';

CREATE TABLE inbox_event (
    event_id        CHAR(36)      NOT NULL COMMENT '上游事件 eventId（UUID）',
    event_type      VARCHAR(64)   NOT NULL COMMENT '事件类型，如 layout.changed / room.eligibility.changed',
    source_service  VARCHAR(16)   NOT NULL COMMENT '上游服务 A',
    business_key    VARCHAR(255)  NOT NULL COMMENT '规范化业务键',
    business_version VARCHAR(64)  NOT NULL COMMENT '生产者业务版本',
    occurred_at     DATETIME(3)   NOT NULL COMMENT '事件发生时间 UTC',
    processed_at    DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本地处理完成时间 UTC',
    PRIMARY KEY (event_id),
    UNIQUE KEY uk_b_inbox_business (event_type, source_service, business_key, business_version, occurred_at),
    KEY idx_b_inbox_processed (processed_at),
    CONSTRAINT ck_b_inbox_id CHECK (CHAR_LENGTH(event_id) = 36),
    CONSTRAINT ck_b_inbox_source CHECK (source_service IN ('A')),
    CONSTRAINT ck_b_inbox_key CHECK (CHAR_LENGTH(TRIM(business_key)) > 0 AND CHAR_LENGTH(TRIM(business_version)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='B 上游事件消费幂等/去重凭据（A 布局与资格事件）';
