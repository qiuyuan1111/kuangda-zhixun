-- 模块 C V0.2 增量评审迁移（R06/R11）
-- 原 V20261215_001 与 V20261215_002 保持不变；本迁移增加推荐记录绑定与 20 分钟配额预留。
SET SESSION time_zone = '+00:00';

ALTER TABLE recommendation_record
    ADD COLUMN recommend_id      VARCHAR(64) NULL DEFAULT NULL COMMENT '正式推荐标识 recommendId（同一请求多教室共用）' AFTER record_id,
    ADD COLUMN tide_rule_version VARCHAR(64) NULL DEFAULT NULL COMMENT '推荐时潮汐规则版本' AFTER input_restriction_version,
    ADD COLUMN floor_cost_version VARCHAR(64) NULL DEFAULT NULL COMMENT '推荐时楼层代价配置版本' AFTER tide_rule_version,
    ADD COLUMN expires_at        DATETIME(3) NULL DEFAULT NULL COMMENT '推荐结果有效期截止 UTC' AFTER issued_at,
    ADD KEY idx_rec_recommend (recommend_id),
    ADD KEY idx_rec_expires (expires_at);

CREATE TABLE recommendation_credential (
    recommend_id        VARCHAR(64)     NOT NULL COMMENT '正式推荐标识 recommendId（高熵随机值）',
    anonymous_session_id VARCHAR(128)   NOT NULL COMMENT '匿名会话标识，不关联学号',
    request_hash        CHAR(64)        NOT NULL COMMENT '规范化查询条件 SHA-256（十六进制）',
    window_start        DATETIME(3)     NOT NULL COMMENT '30 分钟去重窗口起点 UTC',
    room_id             VARCHAR(64)     NOT NULL COMMENT '推荐候选教室',
    layout_version      INT UNSIGNED    NOT NULL COMMENT '布局版本',
    tide_rule_version   VARCHAR(64)     NOT NULL COMMENT '潮汐规则版本',
    floor_cost_version  VARCHAR(64)     NOT NULL COMMENT '楼层代价配置版本',
    issued_at           DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '正式推荐签发时间 UTC',
    expires_at          DATETIME(3)     NOT NULL COMMENT '高亮/推荐有效期截止 UTC',
    PRIMARY KEY (recommend_id, room_id),
    UNIQUE KEY uk_rec_cred_request (anonymous_session_id, request_hash, window_start, room_id),
    KEY idx_rec_cred_expires (expires_at),
    CONSTRAINT ck_rec_cred_fields CHECK (
        CHAR_LENGTH(TRIM(recommend_id)) > 0 AND CHAR_LENGTH(TRIM(room_id)) > 0
        AND layout_version > 0 AND CHAR_LENGTH(request_hash) = 64),
    CONSTRAINT ck_rec_cred_expiry CHECK (expires_at > issued_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C 正式推荐凭证（C-API-06 校验来源、版本与有效期）';

CREATE TABLE quota_reservation (
    reservation_id      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部流水',
    quota_key           VARCHAR(192)    NOT NULL COMMENT '配额维度键（与 recommendation_quota.quota_key 同义）',
    anonymous_session_id VARCHAR(128)   NOT NULL COMMENT '匿名会话标识',
    room_id             VARCHAR(64)     NOT NULL COMMENT '教室',
    layout_version      INT UNSIGNED    NOT NULL COMMENT '布局版本',
    slot                VARCHAR(16)     NOT NULL COMMENT '目标时段',
    window_start        DATETIME(3)     NOT NULL COMMENT '30 分钟去重窗口起点 UTC',
    recommend_id        VARCHAR(64)     NOT NULL COMMENT '关联正式推荐标识',
    reserved_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '扣减时间 UTC',
    expires_at          DATETIME(3)     NOT NULL COMMENT '20 分钟后自动释放时刻 UTC',
    state               VARCHAR(16)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/RELEASED/EXPIRED',
    PRIMARY KEY (reservation_id),
    UNIQUE KEY uk_quota_reservation_dedup (anonymous_session_id, room_id, layout_version, slot, window_start),
    KEY idx_quota_reservation_active (quota_key, state, expires_at),
    KEY idx_quota_reservation_recommend (recommend_id),
    CONSTRAINT ck_quota_res_fields CHECK (
        CHAR_LENGTH(TRIM(quota_key)) > 0 AND CHAR_LENGTH(TRIM(room_id)) > 0
        AND layout_version > 0 AND CHAR_LENGTH(TRIM(slot)) > 0),
    CONSTRAINT ck_quota_res_state CHECK (state IN ('ACTIVE','RELEASED','EXPIRED')),
    CONSTRAINT ck_quota_res_expiry CHECK (expires_at > reserved_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C 配额预留：ACTIVE+未过期计入用量，20 分钟到期释放；唯一约束防并发超发';
