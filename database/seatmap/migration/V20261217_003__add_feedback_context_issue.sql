-- 模块 D V0.2 增量评审迁移（R05/R11）
-- 原 V20261215_001 与 V20261215_002 保持不变；新增反馈上下文签发审计表。
SET SESSION time_zone = '+00:00';

CREATE TABLE feedback_context_issue (
    issue_id        BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '内部流水',
    jti             CHAR(36)        NOT NULL COMMENT '上下文令牌唯一编号（UUID）',
    user_id         VARCHAR(64)     NOT NULL COMMENT '签发绑定用户标识',
    room_id         VARCHAR(64)     NOT NULL COMMENT '教室标识',
    layout_version  INT UNSIGNED    NOT NULL COMMENT '布局版本',
    pos_id          VARCHAR(64)     NOT NULL COMMENT '内部位置标识（不得下发学生端）',
    page_id         VARCHAR(64)     NOT NULL COMMENT '页面会话标识（X-Page-Id）',
    observed_at     DATETIME(3)     NULL DEFAULT NULL COMMENT '所选位置观测时刻；无有效观测时为 NULL，禁止捏造',
    source          VARCHAR(16)     NULL DEFAULT NULL COMMENT '来源 SIMULATED/REPLAY/LIVE，可空',
    issued_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '签发时间 UTC',
    expires_at      DATETIME(3)     NOT NULL COMMENT '到期时间 UTC（签发后 10 分钟）',
    revoked_at      DATETIME(3)     NULL DEFAULT NULL COMMENT '撤销时间 UTC',
    PRIMARY KEY (issue_id),
    UNIQUE KEY uk_ctx_jti (jti),
    KEY idx_ctx_user_expiry (user_id, expires_at),
    KEY idx_ctx_room (room_id, layout_version, issued_at),
    CONSTRAINT ck_ctx_jti CHECK (CHAR_LENGTH(jti) = 36),
    CONSTRAINT ck_ctx_layout CHECK (layout_version > 0),
    CONSTRAINT ck_ctx_source CHECK (source IS NULL OR source IN ('SIMULATED','REPLAY','LIVE')),
    CONSTRAINT ck_ctx_expiry CHECK (expires_at > issued_at),
    CONSTRAINT ck_ctx_revoke CHECK (revoked_at IS NULL OR revoked_at >= issued_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='D 反馈上下文签发审计（R05/R11），存 jti 等最小信息，不存 ctx 明文';
