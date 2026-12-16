-- 模块 C，连接目标由 Flyway 指定。全程 UTC，MySQL 8.0.30+。
-- 仅保存 C 自有数据：楼栋地理配置、楼层成本、潮汐规则、匿名检索会话、推荐消耗台账与配额。
-- A/B/E 数据不落本库，经接口或事件进入 Redis 只读投影；禁止跨库 JOIN 与跨库物理外键。
SET SESSION time_zone = '+00:00';

CREATE TABLE building_geo_config (
    building_id    VARCHAR(16)   NOT NULL COMMENT 'A 楼栋标识，区分大小写，消费端对账',
    building_type  VARCHAR(16)   NOT NULL COMMENT 'C 维护的楼栋分类，供潮汐与路径计算使用',
    gcj_lng        DECIMAL(10,7) NOT NULL COMMENT 'GCJ-02 经度，C 维护，不由 A 提供',
    gcj_lat        DECIMAL(10,7) NOT NULL COMMENT 'GCJ-02 纬度，C 维护',
    floor_count    INT UNSIGNED  NOT NULL COMMENT '楼层数，整数，对齐 SRS §3.4.2',
    config_version BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '乐观锁版本，更新时递增',
    created_at     DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次配置时间',
    updated_at     DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                   ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近配置时间',
    updated_by     VARCHAR(64)   NOT NULL COMMENT '脱敏操作人引用或服务代号',
    PRIMARY KEY (building_id),
    CONSTRAINT ck_geo_type CHECK (building_type IN ('DORM','CANTEEN','TEACHING')),
    CONSTRAINT ck_geo_coord CHECK (gcj_lng BETWEEN -180 AND 180 AND gcj_lat BETWEEN -90 AND 90),
    CONSTRAINT ck_geo_floor CHECK (floor_count BETWEEN 1 AND 200),
    CONSTRAINT ck_geo_editor CHECK (CHAR_LENGTH(TRIM(updated_by)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='C1 楼栋地理与楼层配置，C 权威';

CREATE TABLE floor_cost_config (
    building_id  VARCHAR(16)     NOT NULL COMMENT '楼栋标识，引用地理配置',
    floor_no     SMALLINT UNSIGNED NOT NULL COMMENT '楼层号，从 1 起',
    travel_mode  VARCHAR(16)     NOT NULL COMMENT 'WALK 或 RIDE',
    cost_seconds INT UNSIGNED    NOT NULL COMMENT '该楼层通行成本（秒），路径计算输入',
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                 ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近配置时间',
    updated_by   VARCHAR(64)     NOT NULL COMMENT '脱敏操作人引用或服务代号',
    PRIMARY KEY (building_id, floor_no, travel_mode),
    CONSTRAINT fk_floor_geo FOREIGN KEY (building_id)
        REFERENCES building_geo_config (building_id),
    CONSTRAINT ck_floor_mode CHECK (travel_mode IN ('WALK','RIDE')),
    CONSTRAINT ck_floor_no CHECK (floor_no BETWEEN 1 AND 200),
    CONSTRAINT ck_floor_cost CHECK (cost_seconds BETWEEN 1 AND 3600),
    CONSTRAINT ck_floor_editor CHECK (CHAR_LENGTH(TRIM(updated_by)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='C1 楼层通行成本，C 权威';

CREATE TABLE tide_rule (
    rule_code      VARCHAR(32)  NOT NULL COMMENT '规则编码，全局唯一',
    scope_type     VARCHAR(16)  NOT NULL COMMENT 'BUILDING_TYPE 或 BUILDING',
    scope_value    VARCHAR(64)  NOT NULL COMMENT '分类值或 A 楼栋标识，不设外键',
    weekday_mask   CHAR(7)      NOT NULL COMMENT '周一位次 1 至周日位次 7，1=生效',
    slot_start     VARCHAR(16)  NOT NULL COMMENT '起始时段编码，取值来自 A 的 slot 字典',
    slot_end       VARCHAR(16)  NOT NULL COMMENT '结束时段编码（含）',
    factor         DECIMAL(5,2) NOT NULL COMMENT '潮汐权重系数，须大于 0',
    effective_from DATE         NOT NULL COMMENT '生效日起，按校园当地时区的业务日期',
    effective_to   DATE         NULL DEFAULT NULL COMMENT '失效日（含），空为长期',
    status         VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'DRAFT、ACTIVE 或 DISABLED',
    remark         VARCHAR(255) NULL DEFAULT NULL COMMENT '配置备注，禁止个人信息',
    updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                   ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近配置时间',
    updated_by     VARCHAR(64)  NOT NULL COMMENT '脱敏操作人引用或服务代号',
    PRIMARY KEY (rule_code),
    KEY idx_tide_scope (scope_type, scope_value, status, effective_from),
    CONSTRAINT ck_tide_scope CHECK (scope_type IN ('BUILDING_TYPE','BUILDING')),
    CONSTRAINT ck_tide_status CHECK (status IN ('DRAFT','ACTIVE','DISABLED')),
    CONSTRAINT ck_tide_factor CHECK (factor > 0),
    CONSTRAINT ck_tide_weekday CHECK (REGEXP_LIKE(weekday_mask, '^[01]{7}$')),
    CONSTRAINT ck_tide_range CHECK (effective_to IS NULL OR effective_to >= effective_from),
    CONSTRAINT ck_tide_slot CHECK (CHAR_LENGTH(TRIM(slot_start)) > 0 AND CHAR_LENGTH(TRIM(slot_end)) > 0),
    CONSTRAINT ck_tide_editor CHECK (CHAR_LENGTH(TRIM(updated_by)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C1 潮汐规则参数；潮汐画像不落库（DB-Q01），每次由规则加授权统计在内存计算';

CREATE TABLE search_session (
    session_id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '本库会话流水',
    anonymous_session_id VARCHAR(128)    NOT NULL COMMENT '匿名会话标识，不关联学号',
    building_type        VARCHAR(16)     NULL DEFAULT NULL COMMENT '查询偏好，可空',
    travel_mode          VARCHAR(16)     NULL DEFAULT NULL COMMENT 'WALK 或 RIDE，可空',
    slot                 VARCHAR(16)     NULL DEFAULT NULL COMMENT '目标时段编码，可空',
    layout_version       INT UNSIGNED    NULL DEFAULT NULL COMMENT '检索时输入的 A 布局版本',
    eligibility_version  BIGINT UNSIGNED NULL DEFAULT NULL COMMENT '输入的 A 资格投影版本',
    state_version        BIGINT UNSIGNED NULL DEFAULT NULL COMMENT '输入的 B 四态投影版本',
    restriction_version  BIGINT UNSIGNED NULL DEFAULT NULL COMMENT '输入的 E 限制投影版本',
    result_count         INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '本次返回推荐数',
    created_at           DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '会话创建时间',
    PRIMARY KEY (session_id),
    KEY idx_session_anon (anonymous_session_id, created_at),
    CONSTRAINT ck_session_anon CHECK (CHAR_LENGTH(TRIM(anonymous_session_id)) > 0),
    CONSTRAINT ck_session_btype CHECK (building_type IS NULL OR
        building_type IN ('DORM','CANTEEN','TEACHING','ANY')),
    CONSTRAINT ck_session_tmode CHECK (travel_mode IS NULL OR travel_mode IN ('WALK','RIDE')),
    CONSTRAINT ck_session_slot CHECK (slot IS NULL OR CHAR_LENGTH(TRIM(slot)) > 0),
    CONSTRAINT ck_session_result CHECK (result_count >= 0),
    CONSTRAINT ck_session_versions CHECK (
        (layout_version IS NULL OR layout_version > 0) AND
        (eligibility_version IS NULL OR eligibility_version > 0) AND
        (state_version IS NULL OR state_version > 0) AND
        (restriction_version IS NULL OR restriction_version > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C2 匿名检索会话；不存学号、个人起点终点与移动轨迹';

CREATE TABLE recommendation_record (
    record_id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '本库台账流水',
    session_id                BIGINT UNSIGNED NOT NULL COMMENT '产生推荐的检索会话',
    anonymous_session_id      VARCHAR(128)    NOT NULL COMMENT '冗余会话标识，便于按会话统计与对账',
    building_id               VARCHAR(16)     NOT NULL COMMENT '推荐楼栋',
    room_id                   VARCHAR(64)     NOT NULL COMMENT '推荐教室，不含 posId',
    layout_version            INT UNSIGNED    NOT NULL COMMENT '推荐时的 A 布局版本',
    slot                      VARCHAR(16)     NOT NULL COMMENT '目标时段编码',
    rank_no                   SMALLINT UNSIGNED NOT NULL COMMENT '推荐序次，1 为最优',
    result_type               VARCHAR(16)     NOT NULL DEFAULT 'PREDICTED' COMMENT 'PREDICTED 或 CONFIRMED，预测与实测区分',
    input_eligibility_version BIGINT UNSIGNED NULL DEFAULT NULL COMMENT '推荐时的 A 资格版本快照',
    input_state_version       BIGINT UNSIGNED NULL DEFAULT NULL COMMENT '推荐时的 B 四态版本快照',
    input_restriction_version BIGINT UNSIGNED NULL DEFAULT NULL COMMENT '推荐时的 E 限制版本快照',
    issued_at                 DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '推荐发生时间，台账统计主时间轴',
    trace_id                  CHAR(36)        NULL DEFAULT NULL COMMENT '网关链路 UUID，可空',
    PRIMARY KEY (record_id),
    KEY idx_record_room (room_id, layout_version, slot, issued_at),
    KEY idx_record_anon (anonymous_session_id, issued_at),
    KEY idx_record_issued (issued_at),
    KEY idx_record_session (session_id),
    CONSTRAINT fk_record_session FOREIGN KEY (session_id) REFERENCES search_session (session_id),
    CONSTRAINT ck_rec_type CHECK (result_type IN ('PREDICTED','CONFIRMED')),
    CONSTRAINT ck_rec_rank CHECK (rank_no BETWEEN 1 AND 100),
    CONSTRAINT ck_rec_room CHECK (CHAR_LENGTH(TRIM(room_id)) > 0 AND layout_version > 0
        AND CHAR_LENGTH(TRIM(building_id)) > 0),
    CONSTRAINT ck_rec_slot CHECK (CHAR_LENGTH(TRIM(slot)) > 0),
    CONSTRAINT ck_rec_anon CHECK (CHAR_LENGTH(TRIM(anonymous_session_id)) > 0),
    CONSTRAINT ck_rec_inputs CHECK (
        (input_eligibility_version IS NULL OR input_eligibility_version > 0) AND
        (input_state_version IS NULL OR input_state_version > 0) AND
        (input_restriction_version IS NULL OR input_restriction_version > 0)),
    CONSTRAINT ck_rec_trace CHECK (trace_id IS NULL OR CHAR_LENGTH(trace_id) = 36)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C2 推荐消耗台账，C 权威，只追加，禁止覆盖删除';

CREATE TABLE recommendation_quota (
    quota_key      VARCHAR(192) NOT NULL COMMENT '配额维度，如 anon:{会话哈希}:{日期} 或 global:{规则}',
    window_start   DATETIME(3)  NOT NULL COMMENT '窗口起始时间，UTC',
    window_seconds INT UNSIGNED NOT NULL COMMENT '窗口长度（秒）',
    max_count      INT UNSIGNED NOT NULL COMMENT '窗口内允许上限',
    used_count     INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '已用量，仅原子递增',
    updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                   ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近扣减时间',
    PRIMARY KEY (quota_key, window_start),
    CONSTRAINT ck_quota_window CHECK (window_seconds BETWEEN 1 AND 86400),
    CONSTRAINT ck_quota_max CHECK (max_count BETWEEN 1 AND 100000),
    CONSTRAINT ck_quota_used CHECK (used_count BETWEEN 0 AND max_count)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C2 推荐配额，先扣后推；并发扣减依赖 deduct_quota 条件更新';
