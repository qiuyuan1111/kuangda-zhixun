# 数据库迁移目录

各模块维护自己的 Flyway 迁移，禁止跨库访问：

- `database/resource/migration/`：A 资源与公告（`campus_resource`）；另有 `init/00_create_db_and_users.sql` 环境初始化占位脚本
- `database/monitor/migration/`：B 智能识别（`campus_monitor`）
- `database/search/migration/`：C 查询与推荐（`campus_search`）
- `database/seatmap/migration/`：D 数字孪生（`campus_seatmap`）
- `database/governance/migration/`：E 反馈与治理（`campus_governance`）
- `database/auth/migration/`：认证逻辑库（`campus_auth`，按安全文档另行治理；SQL 仅供评审，执行前需授权）

规则：

1. 已冻结的迁移文件（V20261215 系列、V20261216_002、V20261217_003、V20261217_008 等）不得改写、重命名或删除。
2. 需要新增变更时，新建更高版本号的 Flyway 迁移，并先由组长确认契约/设计影响。
3. 正式/共享环境数据库初始化与迁移重放需组长授权；开发阶段只在本地隔离 MySQL 实例验证。
4. 本仓库只保存迁移 SQL 与环境占位脚本，数据库设计文档和验证记录由组长另行分发。
