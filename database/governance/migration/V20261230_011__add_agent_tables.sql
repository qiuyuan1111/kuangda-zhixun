-- campus_governance only; Flyway target schema pre-created by administrator.

-- 治理效能 Agent（GEA）会话、工具调用、动作提案与审计表（V20261230_011）。

CREATE TABLE agent_session (
  session_id VARCHAR(64) NOT NULL,
  operator_id VARCHAR(64) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (session_id),
  KEY idx_agent_session_operator (operator_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE agent_message (
  message_id BIGINT NOT NULL AUTO_INCREMENT,
  session_id VARCHAR(64) NOT NULL,
  role VARCHAR(16) NOT NULL,
  content TEXT NOT NULL,
  intent VARCHAR(32) NULL,
  degraded TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (message_id),
  KEY idx_agent_message_session (session_id, message_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE agent_tool_call (
  call_id BIGINT NOT NULL AUTO_INCREMENT,
  session_id VARCHAR(64) NOT NULL,
  tool_name VARCHAR(64) NOT NULL,
  params_json TEXT NULL,
  result_summary TEXT NULL,
  status VARCHAR(16) NOT NULL,
  duration_ms BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (call_id),
  KEY idx_agent_tool_session (session_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE agent_action_proposal (
  proposal_id VARCHAR(64) NOT NULL,
  session_id VARCHAR(64) NOT NULL,
  operator_id VARCHAR(64) NOT NULL,
  action VARCHAR(32) NOT NULL,
  target_ref VARCHAR(128) NULL,
  params_json TEXT NOT NULL,
  reason VARCHAR(500) NOT NULL,
  risk_note VARCHAR(500) NULL,
  status VARCHAR(16) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  decided_at DATETIME(3) NULL,
  decided_by VARCHAR(64) NULL,
  result_json TEXT NULL,
  PRIMARY KEY (proposal_id),
  KEY idx_agent_proposal_session (session_id),
  KEY idx_agent_proposal_status (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE agent_audit (
  audit_id BIGINT NOT NULL AUTO_INCREMENT,
  session_id VARCHAR(64) NULL,
  operator_id VARCHAR(64) NOT NULL,
  event VARCHAR(64) NOT NULL,
  detail_json TEXT NULL,
  trace_id VARCHAR(64) NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (audit_id),
  KEY idx_agent_audit_time (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
