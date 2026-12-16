-- 模块 D，连接目标由 Flyway 指定。全程 UTC，MySQL 8.0.30+。
-- 仅保存 A 发布的布局副本。先写版本和点位，再按容量检查结果切换指针。
SET SESSION time_zone = '+00:00';

CREATE TABLE layout_projection (
    room_id         VARCHAR(64)  NOT NULL COMMENT 'A 教室标识，区分大小写',
    layout_version  INT UNSIGNED NOT NULL COMMENT 'A 在本教室内递增的布局版本',
    capacity        INT UNSIGNED NOT NULL COMMENT 'A 已发布布局的实际位置数',
    published_at    DATETIME(3)  NOT NULL COMMENT 'A 的发布时间，UTC',
    projected_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT 'D 首次落库时间',
    PRIMARY KEY (room_id, layout_version),
    CONSTRAINT ck_layout_room CHECK (CHAR_LENGTH(TRIM(room_id)) > 0),
    CONSTRAINT ck_layout_version CHECK (layout_version > 0),
    CONSTRAINT ck_layout_capacity CHECK (capacity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='D1 已发布布局版本，只追加';

CREATE TABLE layout_position (
    room_id         VARCHAR(64)    NOT NULL COMMENT 'A 教室标识',
    layout_version  INT UNSIGNED   NOT NULL COMMENT 'A 布局版本',
    pos_id          VARCHAR(64)    NOT NULL COMMENT 'A 内部位置标识，禁止下发学生端',
    row_no          SMALLINT UNSIGNED NULL DEFAULT NULL COMMENT 'A 行号，可与列号成对缺省',
    col_no          SMALLINT UNSIGNED NULL DEFAULT NULL COMMENT 'A 列号，可与行号成对缺省',
    x               DECIMAL(14,6)  NOT NULL COMMENT 'A 布局坐标系的横坐标',
    y               DECIMAL(14,6)  NOT NULL COMMENT 'A 布局坐标系的纵坐标',
    PRIMARY KEY (room_id, layout_version, pos_id),
    UNIQUE KEY uk_position_grid (room_id, layout_version, row_no, col_no),
    UNIQUE KEY uk_position_xy (room_id, layout_version, x, y),
    CONSTRAINT fk_position_layout FOREIGN KEY (room_id, layout_version)
        REFERENCES layout_projection (room_id, layout_version),
    CONSTRAINT ck_position_id CHECK (CHAR_LENGTH(TRIM(pos_id)) > 0),
    CONSTRAINT ck_position_grid CHECK ((row_no IS NULL) = (col_no IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='D1 指定版本下的座位几何，只追加';

CREATE TABLE layout_head (
    room_id         VARCHAR(64)  NOT NULL COMMENT '已就绪的教室，一室至多一个指针',
    layout_version  INT UNSIGNED NOT NULL COMMENT '已经核对容量的现行版本',
    switched_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT 'D 切换现行版本时间',
    PRIMARY KEY (room_id),
    KEY idx_head_layout (room_id, layout_version),
    CONSTRAINT fk_head_layout FOREIGN KEY (room_id, layout_version)
        REFERENCES layout_projection (room_id, layout_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='D1 现行布局指针，发布时条件前移';
