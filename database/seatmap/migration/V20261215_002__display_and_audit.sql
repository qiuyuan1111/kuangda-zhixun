-- D2 仅保留可重建的显示投影。回放不写此表，过期、失效和限制在读出时再次检查。
SET SESSION time_zone = '+00:00';

CREATE TABLE seat_display_state (
    room_id         VARCHAR(64) NOT NULL COMMENT '教室标识',
    layout_version  INT UNSIGNED NOT NULL COMMENT '布局版本',
    pos_id          VARCHAR(64) NOT NULL COMMENT '内部位置标识',
    display_state   VARCHAR(24) NOT NULL DEFAULT 'UNCONFIRMED' COMMENT 'B 四态映射值，输出前仍须复核有效期',
    camera_id       VARCHAR(64) NULL DEFAULT NULL COMMENT 'B 机位标识',
    session_id      VARCHAR(64) NULL DEFAULT NULL COMMENT 'B 监测会话，非用户登录会话',
    source          VARCHAR(16) NULL DEFAULT NULL COMMENT '实时通道仅允许 SIMULATED 或 LIVE',
    capture_time    DATETIME(3) NULL DEFAULT NULL COMMENT 'B 最近已处理帧的采集时间，防倒序',
    publish_time    DATETIME(3) NULL DEFAULT NULL COMMENT 'B 该帧的发布时间',
    last_valid_capture_time DATETIME(3) NULL DEFAULT NULL COMMENT 'B 最近有效采集时间，失效时保留',
    valid           BOOLEAN NOT NULL DEFAULT 0 COMMENT 'B 本帧有效位，不代表尚未超龄',
    invalid_type    VARCHAR(24) NULL DEFAULT NULL COMMENT 'B 当前生效的监测失效类型',
    signal_at       DATETIME(3) NULL DEFAULT NULL COMMENT 'B 最近一次失效或恢复信号的发生时间',
    restricted      BOOLEAN NULL DEFAULT NULL COMMENT 'E 暂停推荐标志，NULL 表示尚未确认',
    restriction_at  DATETIME(3) NULL DEFAULT NULL COMMENT 'E 限制变化时间或经确认的快照水位',
    updated_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                    ON UPDATE CURRENT_TIMESTAMP(3) COMMENT 'D 投影写入时间，不作采集时间',
    PRIMARY KEY (room_id, layout_version, pos_id),
    CONSTRAINT fk_display_position FOREIGN KEY (room_id, layout_version, pos_id)
        REFERENCES layout_position (room_id, layout_version, pos_id),
    CONSTRAINT ck_display_enum CHECK (display_state IN ('FREE','OCCUPIED','UNCONFIRMED','RESERVED_BY_ITEM')),
    CONSTRAINT ck_display_valid CHECK (valid IN (0,1) AND (valid = 1 OR display_state = 'UNCONFIRMED')),
    CONSTRAINT ck_display_frame CHECK (
        (capture_time IS NULL AND publish_time IS NULL AND source IS NULL AND
         camera_id IS NULL AND session_id IS NULL AND last_valid_capture_time IS NULL AND valid = 0)
        OR
        (capture_time IS NOT NULL AND publish_time IS NOT NULL AND publish_time >= capture_time
         AND source IS NOT NULL AND source IN ('SIMULATED','LIVE')
         AND camera_id IS NOT NULL AND CHAR_LENGTH(TRIM(camera_id)) > 0
         AND session_id IS NOT NULL AND CHAR_LENGTH(TRIM(session_id)) > 0
         AND (last_valid_capture_time IS NULL OR last_valid_capture_time <= capture_time)
         AND (valid = 0 OR (last_valid_capture_time IS NOT NULL AND last_valid_capture_time = capture_time)))
    ),
    CONSTRAINT ck_display_signal CHECK (invalid_type IS NULL OR
        (signal_at IS NOT NULL AND invalid_type IN ('PAUSED','STREAM_LOST','INFERENCE_FAILED','STALE'))),
    CONSTRAINT ck_display_restriction CHECK (
        (restricted IS NULL AND restriction_at IS NULL) OR
        (restricted IS NOT NULL AND restricted IN (0,1) AND restriction_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='D2 每个版本位置一份最近投影，非历史帧库';

-- 从 001 升级时仅为现行布局补建未知项，绝不从旧版本复制状态。
INSERT INTO seat_display_state (room_id, layout_version, pos_id)
SELECT p.room_id, p.layout_version, p.pos_id
FROM layout_head AS h
JOIN layout_position AS p ON p.room_id=h.room_id AND p.layout_version=h.layout_version;

-- 一条输入事件一行，整帧在同一事务内处理。接收端不保存原始载荷或凭证。
CREATE TABLE inbox_event (
    event_id        CHAR(36) NOT NULL COMMENT '上游事件 UUID',
    event_type      VARCHAR(32) NOT NULL COMMENT 'A、B、E 的事件名称',
    schema_version  INT UNSIGNED NOT NULL COMMENT '事件契约版本',
    object_hash     BINARY(32) NOT NULL COMMENT '规范化业务键的 SHA-256',
    business_version VARCHAR(64) NOT NULL COMMENT '生产者提供的业务版本，不按字符串排序',
    occurred_at     DATETIME(3) NOT NULL COMMENT '事件源发生时间',
    payload_hash    BINARY(32) NOT NULL COMMENT '规范化业务载荷的 SHA-256，检测同键异文',
    trace_id        CHAR(36) NOT NULL COMMENT '网关或上游链路 UUID',
    processed_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本地事务处理时间',
    PRIMARY KEY (event_id),
    UNIQUE KEY uk_inbox_business (event_type, object_hash, business_version, occurred_at),
    KEY idx_inbox_processed (processed_at),
    CONSTRAINT ck_inbox_event CHECK (event_type IN ('layout.changed','room.eligibility.changed',
        'seat.state.published','monitor.invalid','restriction.changed')),
    CONSTRAINT ck_inbox_version CHECK (schema_version > 0 AND CHAR_LENGTH(TRIM(business_version)) > 0),
    CONSTRAINT ck_inbox_ids CHECK (CHAR_LENGTH(event_id) = 36 AND CHAR_LENGTH(trace_id) = 36)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='D 事件消费幂等凭据，与投影同事务';

-- 拒绝访问和缺失布局同样需要留痕。与布局、收件记录只逻辑关联，保留期独立。
CREATE TABLE display_audit_log (
    audit_id        BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '本库审计流水',
    log_id          CHAR(36) NOT NULL COMMENT '单条审计 UUID，重试复用',
    trace_id        CHAR(36) NOT NULL COMMENT '网关或服务链路 UUID，可有多条审计',
    event_type      VARCHAR(32) NOT NULL COMMENT '审计事件类别',
    log_level       VARCHAR(8) NOT NULL COMMENT '结构化日志级别',
    service_version VARCHAR(32) NOT NULL COMMENT 'seatmap 发布版本',
    operator_role   VARCHAR(24) NOT NULL COMMENT '经认证后映射的操作角色或系统身份',
    operator_ref    VARCHAR(64) NOT NULL COMMENT '授权系统的脱敏引用或服务代号',
    room_id         VARCHAR(64) NULL DEFAULT NULL COMMENT '相关教室，范围事件或鉴权前可空',
    layout_version  INT UNSIGNED NULL DEFAULT NULL COMMENT '相关布局版本，未取得时可空',
    error_code      INT UNSIGNED NOT NULL COMMENT '统一业务码，成功填 0',
    reason_code     VARCHAR(48) NOT NULL COMMENT '白名单原因码，禁止原始请求和自由文本',
    last_valid_capture_time DATETIME(3) NULL DEFAULT NULL COMMENT '失效时最后有效采集时刻',
    target_at       DATETIME(3) NULL DEFAULT NULL COMMENT '已校验的回放请求时刻',
    occurred_at     DATETIME(3) NOT NULL COMMENT '审计事件发生时间',
    written_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '审计写入时间',
    PRIMARY KEY (audit_id),
    UNIQUE KEY uk_audit_log (log_id),
    KEY idx_audit_room_time (room_id, occurred_at, audit_id),
    KEY idx_audit_trace (trace_id, occurred_at, audit_id),
    KEY idx_audit_written (written_at, audit_id),
    CONSTRAINT ck_audit_ids CHECK (CHAR_LENGTH(log_id) = 36 AND CHAR_LENGTH(trace_id) = 36),
    CONSTRAINT ck_audit_event CHECK (event_type IN ('ACCESS_DENIED','LAYOUT_SWITCH','FRAME_DROPPED',
        'MONITOR_INVALID','MONITOR_RECOVERED','RESTRICTION_CHANGED','FEEDBACK_HANDOFF',
        'REPLAY_ACCESS','ROOM_CLOSED','SYNC_FAILED','EVENT_CONFLICT','SECURITY_DENIED')),
    CONSTRAINT ck_audit_level CHECK (log_level IN ('INFO','WARN','ERROR')),
    CONSTRAINT ck_audit_actor CHECK (CHAR_LENGTH(TRIM(operator_ref)) > 0 AND
        CHAR_LENGTH(TRIM(operator_role)) > 0 AND CHAR_LENGTH(TRIM(service_version)) > 0),
    CONSTRAINT ck_audit_room CHECK ((room_id IS NULL OR CHAR_LENGTH(TRIM(room_id)) > 0)
        AND (layout_version IS NULL OR (room_id IS NOT NULL AND layout_version > 0))),
    CONSTRAINT ck_audit_reason CHECK (CHAR_LENGTH(TRIM(reason_code)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='D3 展示、安全及回放审计，业务账号只追加';
