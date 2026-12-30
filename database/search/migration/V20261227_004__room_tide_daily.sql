-- 模块 C，C-10 历史潮汐日聚合统计（方案 A，2026-12-27 授权新增）。
-- 数据来源：C 消费 B IF-B-01（campus.seat.state.published.v1），结合 A IF-A-02 教室开放资格后，
-- 按 room_id + stat_date + slot 累加有效帧；不保存座位级明细、个体轨迹或任何个人信息。
SET SESSION time_zone = '+00:00';

CREATE TABLE room_tide_daily (
    room_id                    VARCHAR(64)  NOT NULL COMMENT 'A 教室标识',
    slot                       VARCHAR(16)  NOT NULL COMMENT 'A 教学时段编码（双节段首节，如 S3）',
    stat_date                  DATE         NOT NULL COMMENT '校园当地自然日（Asia/Shanghai）',
    room_available             TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '该日该时段 A 判定 AVAILABLE 才入样',
    decidable_seats_total      BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '有效帧可判定座位数累加',
    unknown_seats_total        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '有效帧未知座位数累加',
    recommendable_free_total   BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '有效帧 B AVAILABLE 座位数累加',
    sample_count               INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '纳入统计的有效帧数',
    source                     VARCHAR(16)     NOT NULL DEFAULT 'KAFKA' COMMENT '样本来源：KAFKA（真实聚合）',
    first_capture_at           DATETIME(3)     NOT NULL COMMENT '当天该时段首个有效帧采集时间，UTC',
    last_capture_at            DATETIME(3)     NOT NULL COMMENT '最近有效帧采集时间，UTC',
    updated_at                 DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                               ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    PRIMARY KEY (room_id, slot, stat_date),
    KEY idx_tide_daily_lookup (room_id, slot, stat_date),
    CONSTRAINT ck_tide_daily_available CHECK (room_available IN (0, 1)),
    CONSTRAINT ck_tide_daily_counts CHECK (decidable_seats_total + unknown_seats_total > 0),
    CONSTRAINT ck_tide_daily_samples CHECK (sample_count > 0),
    CONSTRAINT ck_tide_daily_source CHECK (source IN ('KAFKA')),
    CONSTRAINT ck_tide_daily_time CHECK (last_capture_at >= first_capture_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin
  COMMENT='C-10 潮汐日聚合统计，C 权威；只保存聚合计数，供到达时空座预测读取';