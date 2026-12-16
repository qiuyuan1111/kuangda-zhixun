-- ============================================================================
-- 校园智能寻座平台 · 模块 A（教室资源与空闲公告管理子系统）
-- 逻辑库初始化与最小权限账号脚本（仅由 DBA / 运维初始化环境时执行，不纳入 Flyway）
-- 依据：DB-STD V0.1 §2、§4、§5；SRS V4.5 §5.6
-- 注意：密钥禁止入 Git，执行前请通过环境变量或部署系统替换占位符密码。
-- ============================================================================

CREATE DATABASE IF NOT EXISTS `campus_resource`
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

-- 1. 业务运行账号：严格限定仅访问 campus_resource，禁止任何 DDL 与跨库权限
CREATE USER IF NOT EXISTS 'svc_resource_app'@'%'
  IDENTIFIED BY '${RESOURCE_APP_DB_PASSWORD}';

REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'svc_resource_app'@'%';

-- 常规业务表允许 SELECT / INSERT / UPDATE（保留历史与版本，不授予常规 DELETE）
GRANT SELECT, INSERT, UPDATE
  ON `campus_resource`.*
  TO 'svc_resource_app'@'%';

-- 仅对短期幂等记录与发件箱清理授予 DELETE（审计表 resource_audit_log 严禁 UPDATE/DELETE）
-- 生产可进一步按表细化，将 resource_audit_log 权限收敛为仅 SELECT, INSERT：
-- GRANT SELECT, INSERT ON `campus_resource`.`resource_audit_log` TO 'svc_resource_app'@'%';
GRANT DELETE ON `campus_resource`.`idempotency_record` TO 'svc_resource_app'@'%';
GRANT DELETE ON `campus_resource`.`outbox_event` TO 'svc_resource_app'@'%';

-- 2. Flyway 迁移专用账号：仅在发布/CI 阶段执行 campus_resource 的 DDL 与元数据维护
CREATE USER IF NOT EXISTS 'svc_resource_flyway'@'%'
  IDENTIFIED BY '${RESOURCE_FLYWAY_DB_PASSWORD}';

REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'svc_resource_flyway'@'%';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES
  ON `campus_resource`.*
  TO 'svc_resource_flyway'@'%';

FLUSH PRIVILEGES;
