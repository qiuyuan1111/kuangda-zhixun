-- campus_governance only; Flyway target schema pre-created by administrator.

-- UTC connection; MySQL 8.0.17+ (enforced CHECK). Review before shared deployment.

CREATE TABLE ticket_relation (
  relation_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '关联编号',
  ticket_no VARCHAR(64) NOT NULL COMMENT '较小工单号（规范排序）',
  related_ticket_no VARCHAR(64) NOT NULL COMMENT '较大工单号',
  relation_type VARCHAR(32) NOT NULL COMMENT '关联类型',
  relation_status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT '确认状态',
  reason TEXT NOT NULL COMMENT '关联依据',
  operator_id VARCHAR(64) NULL COMMENT '确认或拒绝人员',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  confirmed_at DATETIME(3) NULL COMMENT '处置时间',
  PRIMARY KEY (relation_id),
  UNIQUE KEY uk_ticket_pair (ticket_no, related_ticket_no),
  KEY idx_relation_target (related_ticket_no),
  FOREIGN KEY (ticket_no) REFERENCES feedback_ticket(ticket_no),
  FOREIGN KEY (related_ticket_no) REFERENCES feedback_ticket(ticket_no),
  CHECK (ticket_no < related_ticket_no),
  CHECK (relation_status IN ('PENDING','CONFIRMED','REJECTED')),
  CHECK (relation_status = 'PENDING' OR (operator_id IS NOT NULL AND confirmed_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
