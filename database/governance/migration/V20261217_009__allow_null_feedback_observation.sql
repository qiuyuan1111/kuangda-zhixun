-- campus_governance only; MySQL 8.0.17+.
-- 对齐 D-API-05 契约：无有效观测时允许 observedAt=null（不得伪造），state_mismatch 仍要求非空。
-- 新增迁移须经组长确认后合并；不得修改 V20261215_001 等已冻结迁移。

ALTER TABLE feedback_ticket
  MODIFY COLUMN observed_at DATETIME(3) NULL COMMENT '选位上下文的观测时间；无有效观测时为 NULL，不得伪造',
  MODIFY COLUMN source VARCHAR(16) NULL COMMENT 'SIMULATED / REPLAY / LIVE；无观测来源时为 NULL';
