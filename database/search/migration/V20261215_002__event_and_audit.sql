-- 模块 C，事件消费幂等与检索审计。从 001 升级时不迁移历史数据，两张新表从空开始。
-- 事件载荷本身不落库，落库的是消费凭据与脱敏审计；快照保存在 Redis，可按版本重建。
SET SESSION time_zone = '+00:00';

CREATE TABLE consumed_event (
    event_id         CHAR(36)     NOT NULL COMMENT '上游事件 UUID，幂等键',
    event_type       VARCHAR(32)  NOT NULL COMMENT '只接收四类上游事件（IF-A-05/IF-B-01/IF-B-04/IF-E-04）',
    source_service   VARCHAR(16)  NOT NULL COMMENT 'A、B、E 或 GATEWAY',
    schema_version   INT UNSIGNED NOT NULL COMMENT '事件契约版本',
    business_key     VARCHAR(255) NOT NULL COMMENT '规范化业务键，如 roomId:layoutVersion:slot',
    business_version VARCHAR(64)  NOT NULL COMMENT '生产者提供的业务版本，不按字符串排序',
    occurred_at      DATETIME(3)  NOT NULL COMMENT '上游事件发生时间',
    status           VARCHAR(16)  NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED、REJECTED 或 DEAD',
    trace_id         CHAR(36)     NOT NULL COMMENT '网关或上游链路 UUID',
    processed_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本地处理时间',
    PRIMARY KEY (event_id),
    UNIQUE KEY uk_event_business (event_type, source_service, business_key, business_version, occurred_at),
    KEY idx_event_type_time (event_type, occurred_at),
    KEY idx_event_status (status, processed_at),
    CONSTRAINT ck_event_type CHECK (event_type IN ('room.eligibility.changed',
        'seat.state.published','monitor.invalid','restriction.changed')),
    CONSTRAINT ck_event_source CHECK (source_service IN ('A','B','E','GATEWAY')),
    CONSTRAINT ck_event_status CHECK (status IN ('APPLIED','REJECTED','DEAD')),
    CONSTRAINT ck_event_version CHECK (schema_version > 0 AND CHAR_LENGTH(TRIM(business_version)) > 0),
    CONSTRAINT ck_event_ids CHECK (CHAR_LENGTH(event_id) = 36 AND CHAR_LENGTH(trace_id) = 36
        AND CHAR_LENGTH(TRIM(business_key)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C3 消费事件幂等凭据，按 eventId 去重、按业务键与版本拒绝乱序';

CREATE TABLE search_audit_log (
    audit_id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '本库审计流水',
    log_id               CHAR(36)        NOT NULL COMMENT '单条审计 UUID，重试复用',
    trace_id             CHAR(36)        NULL DEFAULT NULL COMMENT '请求链路 UUID，系统动作可空',
    event_type           VARCHAR(32)     NOT NULL COMMENT '受约束的审计事件类型',
    log_level            VARCHAR(8)      NOT NULL COMMENT 'INFO、WARN 或 ERROR',
    service_version      VARCHAR(32)     NOT NULL COMMENT 'search 服务发布版本',
    anonymous_session_id VARCHAR(128)    NULL DEFAULT NULL COMMENT '关联匿名会话，限阅，系统级动作可空',
    detail               JSON            NULL DEFAULT NULL COMMENT '脱敏动作明细，禁止个人信息与轨迹',
    occurred_at          DATETIME(3)     NOT NULL COMMENT '审计事件发生时间',
    written_at           DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '审计写入时间',
    PRIMARY KEY (audit_id),
    UNIQUE KEY uk_audit_log (log_id),
    KEY idx_audit_action_time (event_type, occurred_at, audit_id),
    KEY idx_audit_trace (trace_id, occurred_at, audit_id),
    KEY idx_audit_written (written_at, audit_id),
    CONSTRAINT ck_audit_event CHECK (event_type IN ('SEARCH','QUOTA_REJECT','DEGRADE',
        'CONFIG_CHANGE','EVENT_APPLY','EVENT_CONFLICT','SYNC_FAILED')),
    CONSTRAINT ck_audit_level CHECK (log_level IN ('INFO','WARN','ERROR')),
    CONSTRAINT ck_audit_ids CHECK (CHAR_LENGTH(log_id) = 36
        AND (trace_id IS NULL OR CHAR_LENGTH(trace_id) = 36)),
    CONSTRAINT ck_audit_actor CHECK (CHAR_LENGTH(TRIM(service_version)) > 0),
    CONSTRAINT ck_audit_anon CHECK (anonymous_session_id IS NULL
        OR CHAR_LENGTH(TRIM(anonymous_session_id)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C3 检索审计，只追加；业务账号无 UPDATE、DELETE 权限';
