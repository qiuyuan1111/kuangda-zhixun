-- campus_governance only; Flyway target schema pre-created by administrator.

-- UTC connection; MySQL 8.0.17+ (enforced CHECK). Review before shared deployment.

CREATE TABLE report_task (
  report_id VARCHAR(64) NOT NULL COMMENT '报告任务号',
  requester_id VARCHAR(64) NOT NULL COMMENT '授权管理员',
  report_scope JSON NOT NULL COMMENT '解析并校验后的范围',
  template_version VARCHAR(32) NOT NULL COMMENT '模板版本',
  status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT '任务状态',
  snapshot_at DATETIME(3) NULL COMMENT '快照时间，生成前可空',
  object_key VARCHAR(512) NULL COMMENT 'OBS 私有对象键',
  file_hash CHAR(64) NULL COMMENT '文件 SHA-256',
  error_message TEXT NULL COMMENT '脱敏失败原因',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  started_at DATETIME(3) NULL COMMENT '领取时间',
  finished_at DATETIME(3) NULL COMMENT '完成时间',
  version BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '乐观锁及领取版本',
  PRIMARY KEY (report_id),
  KEY idx_report_queue (status, created_at),
  KEY idx_report_requester (requester_id, created_at),
  CHECK (status IN ('PENDING','RUNNING','SUCCESS','FAILED')),
  CHECK (status <> 'SUCCESS' OR (snapshot_at IS NOT NULL AND object_key IS NOT NULL AND file_hash IS NOT NULL AND finished_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE report_snapshot (
  snapshot_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '快照编号',
  report_id VARCHAR(64) NOT NULL COMMENT '报告任务号',
  snapshot_at DATETIME(3) NOT NULL COMMENT 'E 本地冻结时点',
  statistics JSON NOT NULL COMMENT '真实统计值',
  source_records JSON NOT NULL COMMENT '源记录标识、版本、时间与来源',
  missing_data_notes JSON NOT NULL COMMENT '缺失说明数组',
  snapshot_hash CHAR(64) NOT NULL COMMENT '规范化快照 SHA-256',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  PRIMARY KEY (snapshot_id),
  UNIQUE KEY uk_snapshot_report (report_id),
  FOREIGN KEY (report_id) REFERENCES report_task(report_id),
  CHECK (JSON_TYPE(missing_data_notes) = 'ARRAY')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
