-- 模块 C，学生账号、服务端会话与学生对话记录（C 自有库 campus_search）。
-- 学生资料跨设备登录恢复；密码仅保存 BCrypt 哈希，登录令牌仅保存 SHA-256 摘要。
SET SESSION time_zone = '+00:00';

CREATE TABLE student_account (
    user_id       CHAR(36)     NOT NULL COMMENT '学生账号唯一标识',
    student_no    VARCHAR(32)  NOT NULL COMMENT '学号/账号（统一小写去空白）',
    name          VARCHAR(64)  NOT NULL COMMENT '显示姓名',
    avatar        MEDIUMTEXT   NOT NULL COMMENT '头像：预设标识或 data:image base64（≤1MB）',
    password_hash VARCHAR(255) NOT NULL COMMENT 'BCrypt 密码哈希',
    created_at    DATETIME(3)  NOT NULL COMMENT '创建时间，UTC',
    updated_at    DATETIME(3)  NOT NULL COMMENT '最近更新时间，UTC',
    PRIMARY KEY (user_id),
    UNIQUE KEY uk_student_account_no (student_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C 模块学生账号资料';

CREATE TABLE student_session (
    token_hash   CHAR(64)    NOT NULL COMMENT '会话令牌 SHA-256 十六进制摘要',
    user_id      CHAR(36)    NOT NULL COMMENT '学生账号标识',
    expires_at   DATETIME(3) NOT NULL COMMENT '会话过期时间，UTC',
    created_at   DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    last_seen_at DATETIME(3) NOT NULL COMMENT '最近访问时间，UTC',
    revoked_at   DATETIME(3) NULL COMMENT '退出登录时间，UTC；未退出为空',
    PRIMARY KEY (token_hash),
    KEY idx_student_session_user (user_id, expires_at),
    CONSTRAINT fk_student_session_user FOREIGN KEY (user_id)
        REFERENCES student_account(user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C 模块学生登录会话';

CREATE TABLE student_chat_history (
    user_id              CHAR(36)    NOT NULL COMMENT '学生账号标识',
    anonymous_session_id VARCHAR(128) NULL COMMENT '寻座对话匿名会话标识',
    messages_json        MEDIUMTEXT  NOT NULL COMMENT '最近 80 条对话消息 JSON 数组',
    updated_at           DATETIME(3) NOT NULL COMMENT '最近保存时间，UTC',
    PRIMARY KEY (user_id),
    CONSTRAINT fk_student_chat_user FOREIGN KEY (user_id)
        REFERENCES student_account(user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C 模块学生智能寻座对话历史快照';