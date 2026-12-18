# resource-service（模块 A：资源与公告管理）

- 技术栈：Java / Spring Boot
- 端口：8081
- 接口契约：`contracts/openapi/module-a.yaml`
- 数据库：`database/resource/migration/`（`campus_resource`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：模块 A 的采集任务、Excel 解析、公告审核、资格/布局维护、管理扩展端点与 Outbox 事件；不得访问其他模块数据库。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/resource/` 新迁移。

## 环境变量配置说明

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `MYSQL_HOST` / `MYSQL_PORT` / `RESOURCE_DB_NAME` | `127.0.0.1` / `3306` / `campus_resource` | MySQL 8 连接地址与库名 |
| `RESOURCE_DB_USER` / `RESOURCE_DB_PASSWORD` | `svc_resource_app` / 空 | 数据库账号与密码（禁止硬编码提交） |
| `FLYWAY_ENABLED` | `false` | 是否启用应用内 Flyway（生产默认由部署统一迁移） |
| `KAFKA_BOOTSTRAP_SERVERS` / `KAFKA_ENABLED` | `127.0.0.1:9092` / `false` | Kafka 集群地址与 Outbox 中继开关 |
| `AUTH_JWKS_URI` | 空 | 统一认证中心 JWKS 地址（`GET /api/v1/auth/jwks`），非空时互斥启用 RS256 验签 |
| `AUTH_ISSUER` | 空 | 启用 JWKS 时必填，强制校验 JWT `iss` |
| `AUTH_AUDIENCE` | 空 | 启用 JWKS 时必填，强制校验 JWT `aud`（支持逗号分隔多受众，兼容字符串/数组 `aud`） |
| `AUTH_JWKS_CACHE_SECONDS` | `300` | JWKS 公钥缓存 TTL（秒） |
| `AUTH_JWKS_MAX_STALE_SECONDS` | `300` | JWKS 刷新失败时的最大容忍陈旧宽限时长（秒，超时后严拒旧键） |
| `AUTH_JWKS_FAILURE_BACKOFF_SECONDS` | `30` | JWKS 刷新失败后的退避冷却时间（秒） |
| `STORAGE_TYPE` | `local` | 归档存储后端：`local`（本地私有目录）或 `obs`（华为云 OBS / MinIO S3 兼容桶） |
| `STORAGE_LOCAL_ROOT` | `./data/obs` | `local` 模式归档根目录 |
| `OBS_ENDPOINT` / `OBS_BUCKET` / `OBS_REGION` | 空 / `campus-resource-obs` / `cn-east-3` | `obs` 模式 S3/OBS 接入点、桶名与区域 |
| `OBS_ACCESS_KEY` / `OBS_SECRET_KEY` | 空 | `obs` 模式 AK/SK（仅通过环境变量注入） |
| `COLLECTOR_ENABLED` / `COLLECTOR_FETCHER_MODE` | `true` / `mock` | 教务采集调度开关与模式（`mock` / `http` / `playwright`） |
| `JWXT_COOKIE` / `JWXT_STORAGE_STATE` | 空 / `./data/collector/jwxt_auth_state.json` | 教务采集会话凭据（仅本地/部署注入，禁止入库） |

> 角色映射说明：默认通过 `campus.resource.auth.role-aliases` 将认证库种子角色 `COLLECTOR` 映射为 `COLLECTOR_SVC`，并通过 `campus.resource.auth.service-client-roles` 将 `/api/v1/auth/service-token` 的 `clientId`/`sub`（`monitor-service` / `recommendation-service` / `student-query-service` / `governance-service` / `collector-service`）映射为 `SERVICE_B~E` / `COLLECTOR_SVC`，可在部署配置中按统一认证最终约定的 `clientId` 覆盖。

## 非功能验收记录

### TN-A-002（数据时效性验收，关联 `STORY-71287443` / `TASK-71287445`）

- **测试类**：`src/test/java/cn/edu/cumt/campus/resource/TimelinessAcceptanceTest.java`
- **执行命令**：`mvn test -Dtest=TimelinessAcceptanceTest`（H2 MySQL 兼容模式 + MockMvc）
- **实测结果**：
  - 重复执行 **100 次**闭环（34 次 `IF-A-07a/b` 公告上传与发布 + 33 次 `IF-A-09` 教室临关/恢复 + 33 次 `IF-A-08` 教学楼停用/启用），提交后立即调用 `IF-A-02`（`GET /api/v1/resource/rooms/{roomId}/eligibility`）**100/100 实时生效**，且同事务写入 100 条 `room.eligibility.changed` Outbox 事件（范围水位单调递增）。
  - 模块 A 提交至立即查询实测耗时（`n=100`）：`min=7.39ms`、`P50=13.45ms`、`P95=40.02ms`、`max=132.65ms`（公告发布 max `132.65ms`、教室临关 max `26.52ms`、楼栋启停 max `18.92ms`），均远低于 3000ms。
- **未执行项**：跨模块 C/D 查询端真实 Kafka 消费与真实 MySQL 查询端 `<= 3 秒` 同步实测 **未执行**（待公共联调环境 C/D/Kafka 就绪后开展联合验收）。
