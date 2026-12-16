-- 校园智能寻座平台 · B 模块 · campus_monitor · MySQL 8.0.16 及以上
-- 由 Flyway 在选定的空业务库执行。运行连接和迁移连接均使用 UTC。无跨库操作。
SET time_zone = '+00:00';

CREATE TABLE camera (
    camera_id VARCHAR(64) NOT NULL COMMENT 'B 分配的机位标识',
    room_id VARCHAR(64) NOT NULL COMMENT 'A 提供的教室号',
    enabled BOOLEAN NOT NULL DEFAULT 1 COMMENT '管理员启停机位，1 为启用',
    PRIMARY KEY (camera_id),
    KEY idx_camera_room (room_id, enabled),
    CONSTRAINT ck_camera_enabled CHECK (enabled IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='机位';

CREATE TABLE monitoring_task (
    task_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT 'B 分配的任务号',
    room_id VARCHAR(64) NOT NULL COMMENT 'A 确认可用的教室号',
    layout_version INT UNSIGNED NOT NULL COMMENT 'A 发布的整数布局版本',
    study_date DATE NOT NULL COMMENT 'A 公告适用的校园日期',
    slot VARCHAR(16) NOT NULL COMMENT 'A 的教学时段编码',
    source VARCHAR(16) NOT NULL COMMENT '任务来源，模拟、回放或实时',
    input_kind VARCHAR(12) NOT NULL COMMENT '输入种类，照片、视频或序列',
    media_ref VARCHAR(255) NULL DEFAULT NULL COMMENT '授权素材对象键，实时流可空',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'B 维护的任务进度',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '数据库登记任务的时刻',
    PRIMARY KEY (task_id),
    KEY idx_task_room (room_id, layout_version, created_at),
    CONSTRAINT ck_task_source CHECK (source IN ('SIMULATED','REPLAY','LIVE')),
    CONSTRAINT ck_task_kind CHECK (input_kind IN ('PHOTO','VIDEO','SEQUENCE')),
    CONSTRAINT ck_task_media CHECK (source = 'LIVE' OR (media_ref IS NOT NULL AND CHAR_LENGTH(TRIM(media_ref)) > 0)),
    CONSTRAINT ck_task_status CHECK (status IN ('PENDING','RUNNING','DONE','FAILED','STOPPED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='监测任务';

CREATE TABLE monitoring_session (
    session_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT 'B 为每次启动分配的会话号',
    task_id BIGINT UNSIGNED NOT NULL COMMENT '对应监测任务',
    camera_id VARCHAR(64) NULL DEFAULT NULL COMMENT '对应机位，独立照片等可空',
    model_version VARCHAR(64) NOT NULL COMMENT '推理服务提供的模型或规则版本',
    started_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本次监测的开始时刻',
    ended_at DATETIME(3) NULL DEFAULT NULL COMMENT '结束时由 B 写入',
    PRIMARY KEY (session_id),
    KEY idx_session_task (task_id, started_at),
    KEY idx_session_camera (camera_id, started_at),
    CONSTRAINT fk_session_task FOREIGN KEY (task_id) REFERENCES monitoring_task (task_id),
    CONSTRAINT fk_session_camera FOREIGN KEY (camera_id) REFERENCES camera (camera_id),
    CONSTRAINT ck_session_time CHECK (ended_at IS NULL OR ended_at >= started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='监测会话';

CREATE TABLE seat_observation (
    session_id BIGINT UNSIGNED NOT NULL COMMENT '所属会话，固定教室、版本及来源',
    sample_no INT UNSIGNED NOT NULL COMMENT '从 0 开始的采样序号，缺帧留空档',
    pos_id VARCHAR(64) NOT NULL COMMENT 'A 在本版布局内分配的位置号',
    frame_seq BIGINT UNSIGNED NOT NULL COMMENT '视频源的帧序号，单张照片取 0',
    media_ms BIGINT UNSIGNED NULL DEFAULT NULL COMMENT '帧在视频内的毫秒数，照片可空',
    capture_time DATETIME(3) NOT NULL COMMENT '采集端记录的实际采集时刻',
    person_seen BOOLEAN NULL DEFAULT NULL COMMENT '模型是否看见有人就座',
    item_seen BOOLEAN NULL DEFAULT NULL COMMENT '模型是否看见座位上有物品',
    confidence DECIMAL(5,4) NULL DEFAULT NULL COMMENT '模型置信度，取值 0 到 1',
    state VARCHAR(24) NOT NULL COMMENT 'B 对本次观测作出的四态判断',
    valid BOOLEAN NOT NULL COMMENT '采样是否有效，1 为有效',
    reason VARCHAR(64) NULL DEFAULT NULL COMMENT '待确认、遮挡或识别失败等原因',
    confirmed_at DATETIME(3) NULL DEFAULT NULL COMMENT 'B 确认状态的时刻，未确认时为空',
    publish_time DATETIME(3) NOT NULL COMMENT 'B 生成可发布结果的时刻',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '数据库实际写入时刻',
    PRIMARY KEY (session_id, sample_no, pos_id),
    UNIQUE KEY uk_obs_frame (session_id, frame_seq, pos_id),
    KEY idx_obs_history (session_id, pos_id, capture_time),
    CONSTRAINT fk_obs_session FOREIGN KEY (session_id) REFERENCES monitoring_session (session_id),
    CONSTRAINT ck_obs_state CHECK (state IN ('AVAILABLE','OCCUPIED','UNKNOWN','RESERVED_BY_ITEM')),
    CONSTRAINT ck_obs_valid CHECK (valid IN (0,1) AND (valid = 1 OR state = 'UNKNOWN')),
    CONSTRAINT ck_obs_person CHECK (person_seen IS NULL OR person_seen IN (0,1)),
    CONSTRAINT ck_obs_item CHECK (item_seen IS NULL OR item_seen IN (0,1)),
    CONSTRAINT ck_obs_conf CHECK (confidence IS NULL OR confidence BETWEEN 0 AND 1),
    CONSTRAINT ck_obs_time CHECK (publish_time >= capture_time AND (confirmed_at IS NULL OR confirmed_at BETWEEN capture_time AND publish_time))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='逐座观测';

CREATE TABLE seat_current_state (
    room_id VARCHAR(64) NOT NULL COMMENT 'B 从任务取得的教室号',
    layout_version INT UNSIGNED NOT NULL COMMENT 'B 从任务取得的布局版本',
    pos_id VARCHAR(64) NOT NULL COMMENT 'A 的内部位置号，与观测一致',
    session_id BIGINT UNSIGNED NOT NULL COMMENT '最近一次接受的观测所属会话',
    sample_no INT UNSIGNED NOT NULL COMMENT '最近一次接受的采样序号',
    invalidated_at DATETIME(3) NULL DEFAULT NULL COMMENT 'B 收到失效信号时标记，正常为空',
    PRIMARY KEY (room_id, layout_version, pos_id),
    UNIQUE KEY uk_current_obs (session_id, sample_no, pos_id),
    CONSTRAINT fk_current_obs FOREIGN KEY (session_id, sample_no, pos_id) REFERENCES seat_observation (session_id, sample_no, pos_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='座位当前状态';

CREATE TABLE monitoring_event (
    event_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT 'B 生成的事件序号，供接收方去重',
    session_id BIGINT UNSIGNED NOT NULL COMMENT '事件所属的会话',
    event_type VARCHAR(24) NOT NULL COMMENT 'B 记录的发布、故障或丢帧类型',
    sample_no INT UNSIGNED NULL DEFAULT NULL COMMENT '关联采样序号，断流时可空',
    frame_seq BIGINT UNSIGNED NULL DEFAULT NULL COMMENT '被丢弃的源帧号，未取到帧时为空',
    severity VARCHAR(8) NOT NULL DEFAULT 'INFO' COMMENT 'B 评定的级别，INFO、WARN、ERROR',
    last_valid_capture_time DATETIME(3) NULL DEFAULT NULL COMMENT '故障前最近有效的采集时刻',
    occurred_at DATETIME(3) NOT NULL COMMENT '发布时刻或异常发生时刻',
    recovered_at DATETIME(3) NULL DEFAULT NULL COMMENT '恢复通知记录的恢复时刻',
    trace_id CHAR(36) NOT NULL COMMENT '网关或 B 生成的请求跟踪号',
    sent_at DATETIME(3) NULL DEFAULT NULL COMMENT '投递成功后写入，未投递时为空',
    PRIMARY KEY (event_id),
    KEY idx_event_session (session_id, occurred_at),
    KEY idx_event_pending (sent_at, event_id),
    CONSTRAINT fk_event_session FOREIGN KEY (session_id) REFERENCES monitoring_session (session_id),
    CONSTRAINT ck_event_type CHECK (event_type IN ('STATE_PUBLISHED','PAUSED','STREAM_LOST','INFERENCE_FAILED','STALE','DUPLICATE_FRAME','LATE_FRAME','LAYOUT_CHANGED')),
    CONSTRAINT ck_event_sample CHECK (event_type <> 'STATE_PUBLISHED' OR sample_no IS NOT NULL),
    CONSTRAINT ck_event_severity CHECK (severity IN ('INFO','WARN','ERROR')),
    CONSTRAINT ck_event_time CHECK (recovered_at IS NULL OR recovered_at >= occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='监测事件';
