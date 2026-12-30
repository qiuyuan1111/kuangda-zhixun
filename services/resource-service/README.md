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
| `REVIEW_OVERDUE_CHECK_INTERVAL_MS` | `60000` | 待审公告 60 分钟核验逾期扫描间隔（毫秒） |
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
| `COLLECTOR_HOURLY_POLLING_ENABLED` | `false` | 是否启用 08:00~20:00 当天多次整点轮询（默认关闭，改为每日单次采集当天 + 次日；单次窗口触发时若服务不可用则当天不会自动补跑，需人工触发/补传） |
| `COLLECTOR_DAILY_RUN_HOUR` | 空 | 每日单次双日采集覆盖小时（北京时间，0~23）。**默认留空**，由开放规则 `opening_rule.prefetch_hour_local`（`IF-A-11b`，迁移基线 `21`，生产已调为 `8`）动态控制；仅在显式配置时覆盖规则值 |
| `JWXT_QUERY_URL` / `JWXT_EXPORT_URL` / `JWXT_REFERER_URL` / `JWXT_BASE_URL` | `https://jwxt.cumt.edu.cn/...` | 教务采集目标地址（默认强制 HTTPS，且 `query-url` 与 `export-url` 必须同源并命中主机白名单） |
| `JWXT_ALLOW_INSECURE_HTTP` | `false` | 显式 HTTP opt-in 开关（默认 `false` 拒绝明文 HTTP）。2026-12-23 实测 `jwxt.cumt.edu.cn:443` TCP 超时、HTTP 返回 302 至 `http://.../login_slogin.html`；**仅限本机或受信校园网络调试时显式设为 `true` 并配合 `http://` 地址使用，存在明文传输风险，禁止用于公网/生产环境** |
| `JWXT_COOKIE` / `JWXT_COOKIE_FILE` / `JWXT_STORAGE_STATE` | 空 / `./data/collector/jwxt_cookie.txt` / `./data/collector/jwxt_auth_state.json` | 教务采集会话凭据（仅本地/部署注入，禁止入库；`JWXT_COOKIE` 为空时自动读取 `JWXT_COOKIE_FILE`；落盘时自动尝试收敛为仅当前用户可读写权限 POSIX `0600`，调试完毕请及时删除） |
| `JWXT_INTERACTIVE_LOGIN_ON_EXPIRED` | `false` | 教务 Cookie 缺失或返回 `901/302/401/403`/非 JSON 重定向时，是否自动弹出可见浏览器供用户手动输入账号密码/验证码重登并重试一次（默认 `false` 保持无头 CI/服务端快速失败） |
| `JWXT_PROMPT_LOGIN_BEFORE_ROUND` | `false` | 每轮采集开始前是否先弹出一次可见浏览器供用户手动登录教务系统（适合本机交互式全量采集） |

> 角色映射说明：默认通过 `campus.resource.auth.role-aliases` 将认证库种子角色 `COLLECTOR` 映射为 `COLLECTOR_SVC`，并通过 `campus.resource.auth.service-client-roles` 将 `/api/v1/auth/service-token` 的 `clientId`/`sub`（`monitor-service` / `recommendation-service` / `student-query-service` / `governance-service` / `collector-service`）映射为 `SERVICE_B~E` / `COLLECTOR_SVC`，可在部署配置中按统一认证最终约定的 `clientId` 覆盖。

## 矿大南湖校区基线数据与布局模板

- 依据 `DB-STD §5`，Flyway 迁移不包含演示/业务初始化数据；联调初始化脚本位于 [`scripts/seed_cumt_resources.py`](./scripts/seed_cumt_resources.py)，包含矿大教务实采的博 1~博 5 共 243 间实体教室（[cumt_nanhu_rooms.json](./scripts/cumt_nanhu_rooms.json)）及三区两过道基准布局生成与自检，详见 [LAYOUT_TEMPLATES.md](./scripts/LAYOUT_TEMPLATES.md)。
- 真实布局校准（2026-12-22）：已统一俯视图为**讲台朝上、左墙（W）/ 中区（M）/ 右窗（R）**（与模块 B 机位一致），基于矿大课堂实录全景与模块 B 四间教室标定核对完成 14 档中 **8 档（212 / 242 间，87.6%）** 模板校准与跨博 1~博 5 共 **11 间代表教室** 逐排建模（含联调四室 `B2-B204` 110 座、`B3-A103`/`B3-B102` 137 座、`B4-C104` 70 座及 `B1-A301` 170 座）；其余 6 档（30 / 242 间，12.4%）明确标注为未拍摄推断模板。仓库仅保留抽象坐标 JSON、脚本与文档，不含任何含人脸的视频截图。

## 非功能验收记录

### TN-A-002（数据时效性验收，关联 `STORY-71287443` / `TASK-71287445`）

- **测试类**：`src/test/java/cn/edu/cumt/campus/resource/TimelinessAcceptanceTest.java`
- **执行命令**：`mvn test -Dtest=TimelinessAcceptanceTest`（H2 MySQL 兼容模式 + MockMvc）
- **实测结果**：
  - 重复执行 **100 次**闭环（34 次 `IF-A-07a/b` 公告上传与发布 + 33 次 `IF-A-09` 教室临关/恢复 + 33 次 `IF-A-08` 教学楼停用/启用），提交后立即调用 `IF-A-02`（`GET /api/v1/resource/rooms/{roomId}/eligibility`）**100/100 实时生效**，且同事务写入 100 条 `room.eligibility.changed` Outbox 事件（范围水位单调递增）。
  - 模块 A 提交至立即查询实测耗时（`n=100`）：`min=7.39ms`、`P50=13.45ms`、`P95=40.02ms`、`max=132.65ms`（公告发布 max `132.65ms`、教室临关 max `26.52ms`、楼栋启停 max `18.92ms`），均远低于 3000ms。
- **未执行项**：跨模块 C/D 查询端真实 Kafka 消费与真实 MySQL 查询端 `<= 3 秒` 同步实测 **未执行**（待公共联调环境 C/D/Kafka 就绪后开展联合验收）。

### TN-A-003（规则正确性验收，关联 `STORY-71287447` / `TASK-71287449`）

- **测试类**：`src/test/java/cn/edu/cumt/campus/resource/RuleCorrectnessAcceptanceTest.java`
- **执行命令**：`mvn test -Dtest=RuleCorrectnessAcceptanceTest`（H2 MySQL 兼容模式 + MockMvc）
- **实测结果**：
  - 执行 **100 组**边界用例，覆盖默认 `DISABLED > CLOSED > SOURCE_UNAVAILABLE > NO_NOTICE > EXPIRED > NOT_LISTED > AVAILABLE` 短路优先级（可通过 `disablePolicy.priorityOrder` 配置覆盖）、`[validFrom, validTo]` 毫秒级边界、4 种 `sourceStatus`、0 间合法空表撤下、`S1~S10`/`s1~s10`/非法时段拦截、同时间复用到期/缺失 `baseVersion`、以及布局 `posId`/坐标唯一性与精度范围校验，**100/100 全部通过（通过率 100%）**。

### TN-A-004（可靠性容错与恢复验收，关联 `STORY-71287451` / `TASK-71287453`）

- **测试类**：`src/test/java/cn/edu/cumt/campus/resource/ReliabilityAcceptanceTest.java`
- **执行命令**：`mvn test -Dtest=ReliabilityAcceptanceTest`（H2 MySQL 兼容模式 + MockMvc）
- **实测结果**：
  - **教务查询/导出失败**：复查 1 次（共 2 次调用）后进入 `FETCH_FAILED`，生成 `campus.health.notice.v1` 健康告警，既有 `3-4` 节基线已发布公告零受损、零误发布。
  - **上传中断与回执丢失**：上传中断进入 `UPLOAD_FAILED`（不误标 `SOURCE_UNAVAILABLE`），恢复后按阶段就地续传推进至 `PARSED` 且未重查教务；完整原件回执丢失按同一 `Idempotency-Key` 重复上传返回完全一致的 `noticeId`，无重复建单/归档。
  - **Excel 明细解析失败与损坏文件**：含未匹配实体教室/非法座位数明细行时 `IF-A-07b CONFIRM` 返回 `40001` 严禁发布，损坏 `.xlsx` 字节直接返回 `40001` 拒绝入库，基线公告 `100%` 完好。
  - **健康探针与持久化台账**：`/actuator/health` 响应 `UP`（实测 `22.26ms << 60000ms`），已核验发布公告、`notice_scope_state`、`room_slot_eligibility` 与采集任务记录零丢失。
- **未执行项**：独立 OS 进程强杀重启连接真实 MySQL 8.0 实例的 60 秒恢复实测 **未执行**（待公共部署环境就绪后验证）。

### TN-A-005（安全性与权限隔离验收，关联 `STORY-71287455` / `TASK-71287457`）

- **测试类**：`src/test/java/cn/edu/cumt/campus/resource/SecurityAcceptanceTest.java`
- **执行命令**：`mvn test -Dtest=SecurityAcceptanceTest`（H2 MySQL 兼容模式 + MockMvc）
- **实测结果**：
  - 构造 **25 组**未授权与越权请求（无令牌 / 伪造令牌 `40101`、`STUDENT` 越权访问资格/布局/上传/审核/规则/审计、`COLLECTOR_SVC` 越权审核/改行/停楼、`SERVICE_C` 越权查 `posId` 布局及停用楼栋、`SERVICE_B` 越权读规则、`RESOURCE_ADMIN` 越权登记移交、`SERVICE_E` 越权处置工单 `40301`），**25/25 100% 拦截**，全库 15 张业务表行数、`seat_position`/`notice_scope_state`/`room_slot_eligibility` 等受保护字段与实体版本号**零变更**（401/403 不写业务审计；若后续记录安全审计仅允许 `SECURITY` 类别）。

### TN-A-006（扩展性与零代码改动配置生效验收，关联 `STORY-71287459` / `TASK-71287461`）

- **测试类**：`src/test/java/cn/edu/cumt/campus/resource/ExtensibilityAcceptanceTest.java`
- **执行命令**：`mvn test -Dtest=ExtensibilityAcceptanceTest`（H2 MySQL 兼容模式 + MockMvc）
- **实测结果**：
  - 在不修改任何核心业务代码的前提下，通过配置与管理接口动态新增教学楼 `B6`（`博6`）与新宿舍 `DORM-NEW`、新增教室 `B6-A101`（发布 `5x6=30` 座新布局）与 `B2-C999`，并将开放规则从 `RULE-2026-V1.0` 动态升级扩展晚间 `11-12` 节（`S11`/`S12` -> `11-12`，升级前查 `B6-A101` 的 `S11` 返回 `40001`，升级至 `RULE-2026-V1.1` 后查 `S11` 返回 `200`（`periodPair=11-12`、`reason=NO_NOTICE`）；随后导入并确认 `B2-C999` 的 `3-4` 节公告后查 `S3` 返回 `AVAILABLE`；进一步以 `B6` + `periods=[11,12]` 导入并确认 `博6-A101` 的教务明细（台账动态匹配 `VALID`），查 `B6-A101` 的 `S11` 返回 `AVAILABLE`；校历写入亦正常生效），**1/1 通过**。
  - 教务明细物理教室匹配已改为**按台账动态匹配**（`classroom.academic_venue_name` + 楼栋/场地类别范围），支持 `博6` 等零代码新增楼栋；仅名称含“线上”的非实体场地（如“博5-BC区线上教室”）自动留痕 `REMOVED`，其余无法匹配的场地一律标记 `ERROR(VENUE_NAME)` 并在 `CONFIRM` 时阻断发布，不再静默丢弃。

### TN-A-007（可追溯性与审计日志完整率验收，关联 `STORY-71287463` / `TASK-71287465`）

- **测试类**：`src/test/java/cn/edu/cumt/campus/resource/TraceabilityAcceptanceTest.java`
- **执行命令**：`mvn test -Dtest=TraceabilityAcceptanceTest`（H2 MySQL 兼容模式 + MockMvc）
- **实测结果**：
  - 连续执行 **100 次**核心变更写操作（楼栋建档 1 次 + 教室建档 1 次 + 楼栋启停 24 次 + 教室临关/恢复 24 次 + 布局迭代发布 10 次 + 校历配置 10 次 + 开放规则升级 10 次 + 公告核验确认发布 20 次；连同前置 20 次公告录入共生成 **120 条**审计日志）。
  - 数据库与 `A-API-22`（`GET /api/v1/resource/audit-logs` 分页拉取）均按 **120 条**精确断言：100 次核心操作逐项记录 `traceId`/`eventCategory`/`actionType`/`targetType`/`targetId` 并与数据库一一对照，20 次前置上传单独核算；再以 `auditId` 为键比较数据库与分页接口的 ID 集合，并逐字段核对 `eventCategory`/`actionType`/`targetType`/`targetId`/`resultCode`/`operatorId`/`operatorRole`/`traceId`/`createdAt`/`beforeSnapshot`/`afterSnapshot` 一致，关键字段**完整率 100%**，**1/1 通过**。

## 复审阻塞项修复与回归验证（2026-12-19）

针对 `#349` 复审阻塞项已完成修复并补充回归测试：

- **规则配置运行期生效**：公告有效期按 `slotMapping.doubleSlots.{periodPair}.start/end` 与 `validityPolicy.expireAtSlotEnd` 计算（`true` 为 `[时段开始, 时段结束]`，`false` 为整日 `[00:00:00, 23:59:59]`，缺省 `true`；规则缺时段时回落 V20261216_002 默认时段）；`disablePolicy.priorityOrder` 按配置顺序决定不可用原因优先级（默认顺序与冻结迁移一致，未知令牌忽略并补齐默认项）；`prefetchHourLocal` 通过每小时调度的动态预取轮次和 `runHourlyTodayRound` 避让逻辑生效；`reEvaluateOnRestore` 在本服务中恒等价生效（资格每次查询均按当前状态实时重算，无停用缓存覆盖）。
- **教务明细动态匹配**：移除 `^博[1-5]-` 固定正则；先按 `building_id + venue_category + academic_venue_name` 查台账，命中即 `VALID`；仅名称含“线上”的非实体场地标记 `REMOVED`；其余无法匹配场地标记 `ERROR(VENUE_NAME)` 计入 `unresolvedErrorCount` 并阻断 `CONFIRM`。
- **幂等键与任务台账**：人工补传写入 `collection_task.upload_idempotency_key` 前统一归一化并按 `(callerId, endpoint, normalizedKey)` 做 SHA-256 得 64 字符存储键，支持 65~128 字符合法 `Idempotency-Key` 且避免跨调用方同键撞唯一约束；`IdempotencyService` 命中过期记录时按未命中处理；`A-API-18 uploadIdempotencyKey` 校验 ≤64 且占用冲突返回 40901；`A-API-19` 保持 `uploadIdempotencyKey` `null` 语义。
- **A-API-13/14/16/17/18 校验**：UseCase 层补齐枚举（`triggerMode`/`sourceType`/`stage`）、必填、长度（楼栋/教室/布局/任务字段）、非负计数、`(campus, academicBuildingCode)` 唯一性与 `additionalProperties:false` 未知字段拒绝；全局 Jackson 开启 `fail-on-unknown-properties` 使 record DTO 同样拒绝未知字段。
- **ScopeObject.periods 契约范围**：`CollectionScope.toPeriodPair()` 支持单节（映射到所属双节段）与 `1-2`/`3-4`/`5-6`/`7-8`/`9-10`/`11-12` 连续双节段，拒绝越界（>12）、非连续、空数组及长度 >2，非法输入统一返回 `40001`。
- **未录入明细的公众号图片禁止发布**：`NoticeReviewUseCase` 在 `CONFIRM` 归档旧版前校验，`WECHAT_IMAGE` 且明细行为空时返回 `40001`，旧公告/逐室资格/范围状态/Outbox 事件均不变；`ACADEMIC_EXCEL` 的合法 0 间空表（`isZeroEmptyList=true`）仍按 `BR-A-013` 正常撤下全部教室。
- **上传归属校验**：上传入口统一校验 `scope` 字段为规范值（必填、长度上限、**拒绝首尾空白**；缺失 `term`/`venueCategory` 等返回 `40001` 而非 500），并校验 `scope.campus` 与楼栋 `building.campus` 一致；采集上传额外核对任务 `campus/termCode/academicWeek/weekday/buildingId/venueCategory/periodPair/targetDate`，副本“查询信息”同步核对校区/学期/周次/星期；只改校区、校区名前多空格或任务归属不一致即 `40001` 且无任何写入（不产生第二条范围记录，原公告/资格/事件不变）。`NoticeReviewUseCase` 在 `CONFIRM` 前再次核对公告校区与楼栋归属一致，防御历史脏数据按错误校区发布并覆盖同楼栋教室资格。
- **上传幂等摘要包含 `roundId`**：`computeRequestHash` 纳入 `roundId`，同轮次同键重试返回原 `noticeId`，只改 `roundId` 复用同一 `Idempotency-Key` 返回 `40901`。
- **回归测试**：新增 `NoticePolicyValidityRegressionTest`（8 用例）、`ApiValidationRegressionTest`（3 用例）、`UploadPublishGuardRegressionTest`（4 用例）、`MigrationConstraintAlignmentTest`（冻结迁移 SQL 与 UseCase 校验/默认策略静态对照，始终执行）、`MySqlMigrationSchemaTest`（Testcontainers MySQL 8.0.36 + Flyway 迁移与 CHECK/UNIQUE 约束，需可用 Docker 守护进程）；`ExtensibilityAcceptanceTest` 补充 `博6-A101` + `11-12` 全链路。本机全量 `mvn test`：**Tests run: 49, Failures: 0, Errors: 0, Skipped: 1**（仅 `MySqlMigrationSchemaTest` 因本机无 Docker 跳过）。当前 GitHub Actions `quality-gate` 运行环境同样未提供可连接的 Docker 守护进程，该用例在 CI 也按约定跳过，因此 **真实 MySQL 8.0 + Flyway 迁移执行未完成，不得记为通过**；需在具备 Docker/MySQL 的环境补跑 `MySqlMigrationSchemaTest` 后再闭环该项验证。

## 首轮联调阻塞修复与真实 MySQL 验证（2026-12-22，Issue #375）

- **真实 MySQL 启动失败（默认 `spring.jpa.hibernate.ddl-auto=validate`）**：保持默认 `validate`、不修改冻结迁移，也不以 `ddl-auto=none` 绕过。对齐实体映射与 `V20261215_001` 实际列类型：
  - `TINYINT UNSIGNED` / `SMALLINT UNSIGNED` 列（`academic_calendar.academic_week/weekday`、`collection_task.academic_week/weekday/fetch_attempt_count/upload_attempt_count`、`idempotency_record.http_status`、`opening_rule.review_timeout_minutes/prefetch_hour_local`、`outbox_event.retry_count`、`seat_layout.grid_rows/grid_cols`、`seat_position.row_no/col_no`）改用自定义 Hibernate `UnsignedTinyIntJdbcType` / `UnsignedSmallIntJdbcType`：schema 校验按 JDBC `TINYINT`/`SMALLINT` 匹配真实 MySQL 无符号列，运行时以 Java `int` 绑定/读取，保留 `0..255` 与 `0..65535` 无符号范围；极值列仅在 H2 测试 `create-drop` 建表时通过 `columnDefinition = "INT"` 放宽，不影响 MySQL `validate`。
  - `notice.content_sha256`、`source_file.sha256_checksum`、`idempotency_record.request_hash`、`resource_audit_log.trace_id`、`outbox_event.trace_id` 对齐实际 `CHAR`；9 个 `JSON` 列（`opening_rule.*`、`notice.diff_summary_json`、`source_file.query_info_meta`、`outbox_event.payload_json`、`resource_audit_log.before/after_snapshot`、`idempotency_record.response_body_json`）按 `LONGVARCHAR` 映射，匹配 MySQL JSON 列且不改变读写语义。
- **A/B 时间格式不兼容**：新增 `ApiTimeFormat`（`yyyy-MM-dd'T'HH:mm:ss` + 可选 3~9 位小数秒 + `+08:00`），A 对外 `validFrom/validTo`、`createdAt`、`reviewDueAt`、Outbox 事件时间等统一**始终输出秒**（如 `2026-12-22T00:00:00+08:00`、`2026-12-22T12:00:00+08:00`），同时保留非零毫秒/微秒精度，避免整分/整点省略秒导致 B IF-B-02 返回 50301。
- **新增/调整回归测试**：
  - `ApiTimeFormatTest`（2 用例）：整点/整分必带秒、小数秒保留、null；
  - `NoticePolicyValidityRegressionTest` 扩展整日有效期断言：实际 API 返回 `00:00:00+08:00` / `23:59:59+08:00`（原整分回归断言同步更新为带秒）；
  - `RealMySqlStartupVerificationTest`（环境变量 `RESOURCE_IT_MYSQL_URL` 启用；无真实 MySQL 时跳过）：Flyway 执行三份冻结迁移 → Spring 上下文以 `validate` 启动 → 校验列类型仍为 `tinyint unsigned` / `smallint unsigned` → Hibernate 写入并读回 `academic_week=255`、`row_no=32768`、`col_no=65535`、`grid_rows/grid_cols=65535` → `/actuator/health` 200 `UP`。
- **本机实测证据（2026-12-22）**：
  - 隔离真实 MySQL **8.4.13**（`127.0.0.1:3307`）空库 `campus_resource_it`：Flyway 成功执行 3 份迁移；`mvn -Dtest=RealMySqlStartupVerificationTest test` → **Tests run: 1, Failures: 0, Errors: 0, Skipped: 0**；
  - 打包 JAR 连接已迁移的真实 MySQL `campus_resource`：启动日志 `Tomcat started on port 18081` / `Started ResourceServiceApplication in 8.855 seconds`，`GET /actuator/health` → `200 {"status":"UP"}`；
  - H2 常规全量 `mvn test`：**Tests run: 52, Failures: 0, Errors: 0, Skipped: 2**（跳过为需 Docker 的 `MySqlMigrationSchemaTest` 与未设置 `RESOURCE_IT_MYSQL_URL` 的 `RealMySqlStartupVerificationTest`；后者在本机真实 MySQL 环境已实跑通过）；
  - 未执行/未声称：真实 Kafka→D 消费/SSE/回放、Redis、真实 Auth/JWKS/OBS 集群、PL02–PL04、Docker Testcontainers 用例；Kafka 异步链路与第二轮联调仍待 Kafka 就绪后执行。

## Agent 只读业务工具接口（A-API-25 ~ A-API-28）

按方案 A（C 为统一业务 Agent，A/B/D/E 提供只读业务工具），模块 A 新增独立只读工具接口，供统一 Agent 通过 `SERVICE_C` 服务令牌或 `RESOURCE_ADMIN` 令牌调用（不改既有 IF-A / A-API 冻结接口语义，契约见 `contracts/openapi/module-a.yaml` 与 `campus-openapi.yaml`）：

- `GET /api/v1/resource/agent-tools/notices`（A-API-25）：公告只读分页查询，默认仅返回 `status=PUBLISHED`（`SERVICE_C` 仅限 `PUBLISHED`，传其他状态返 `40301` 且不暴露内部 `review_remark`），支持 `date` / `from` / `to` / `slot` / `periodPair` / `buildingId` / `roomId` / `venueCategory` / `status` / `page` / `pageSize`。
- `GET /api/v1/resource/agent-tools/notices/{noticeId}`（A-API-26）：公告只读详情与结构化 `abnormalSummary`（`SERVICE_C` 仅限读取 `PUBLISHED` 公告详情且不暴露内部 `review_remark`），供 C 模板直接引用。
- `GET /api/v1/resource/agent-tools/rooms/{roomId}/layout-summary`（A-API-27）：教室已发布布局脱敏摘要，返回 `roomId`、`layoutVersion`、`grid`、`totalSeats`、`aisleCols` 与中性分区统计（`W/M/R` 仅几何方位），**严禁返回 `posId` 或座位级标识**（对齐 `BR-A-004` / `TN-A-005`）。
- `GET /api/v1/resource/agent-tools/collection-tasks`（A-API-28）：采集任务只读查询（运维/管理视角，字段 `stage`/`targetDate` 与冻结 `A-API-19` 对齐，无 `nextRunAt`、个人信息或 `uploadIdempotencyKey`）。

权限与约束：仅 `SERVICE_C` 与 `RESOURCE_ADMIN` 可访问；其他身份返回 `403/40301`，未认证返回 `401/40101`；严格只读零写入；既有 `IF-A-03` 与 `IF-A-10a` 权限保持不变。

验证：`AgentToolIntegrationTest` 覆盖权限隔离、筛选逻辑、结构化异常摘要、脱敏无 `posId`/无幂等键、零写入与旧接口隔离；详见对应 PR 测试证据。

## 健康巡检只读接口（A-API-29 ~ A-API-30，对接 FR-E-009）

面向模块 E 主动健康巡检（`HealthPatrolProbe`），模块 A 新增两个最小权限只读接口（契约见 `contracts/openapi/module-a.yaml` 与 `campus-openapi.yaml`，关联 Issue `#564` / `STORY-71411622`）：

- `GET /api/v1/resource/health/notices`（A-API-29）：支持 `date` / `slot` / `buildingId` / `roomId` / `page` / `pageSize`；返回 `checkedAt` 与教室时段公告健康状态（`HEALTHY` / `NOTICE_EXPIRED` / `NOTICE_MISSING` / `SOURCE_UNAVAILABLE`），不含原件、审核备注或审核人信息。
- `GET /api/v1/resource/health/collection-tasks`（A-API-30）：支持 `date` / `from` / `to` / `buildingId` / `status` / `latestOnly`（默认 `true`，先按 `(targetDate, buildingId, periodPair)` 取最新任务再按 `status` 过滤）/ `page` / `pageSize`；返回 `checkedAt` 与脱敏采集任务健康摘要（`SUCCESS` / `FETCH_FAILED` / `UPLOAD_FAILED` / `RUNNING`、`lastSuccessAt`、`completedAt`、脱敏 `errorReason`），不含 `uploadIdempotencyKey`、凭据、URL 或文件路径。

权限与约束：**仅允许 `SERVICE_E` 调用**；其余角色（含 `RESOURCE_ADMIN`/`COLLECTOR_SVC`/`SERVICE_B`/`SERVICE_C`/`SERVICE_D`/`STUDENT`）返 `40301`，未认证返 `40101`；严格只读零写入。验证见 `ResourceHealthPatrolIntegrationTest`（`TC-HP-01` ~ `TC-HP-10`）。

## 模块 A 管理端专属 Agent（ResourceCopilot 智能核验助手）

在保持方案 A 与冻结契约完全不变的前提下，分支 `feat/a-resource-copilot-agent` 在模块 A 管理端独立实现了「矿大资源公告多模态录入与智能核验助手（ResourceCopilot）」：

- **定位与角色边界**：仅限 `RESOURCE_ADMIN` 访问，不向学生端开放、不与 C 模块学生寻座 Agent 冲突；覆盖四类管理端高频痛点：`PATROL`（待审公告与采集异常巡检）、`DIAGNOSE_NOTICE`（公告明细异常诊断与跨楼栋修复建议）、`SCHEDULE_PARSE`（自然语言调课/停课/临关解析与动作草案）、`NOTICE_INGEST`（公众号图文/通知文本多模态录入草案）。
- **状态机（FSM，9 态枚举）**：`IDLE → PERCEIVING → PLANNING → EXECUTING_TOOL → VERIFYING → AWAITING_HUMAN_CONFIRM → COMPLETED / DEGRADED_FALLBACK / REJECTED`。
- **双模式策略规划与 3 秒硬超时降级**：`AgentPlannerPort` 封装 `DeterministicRulePlanner`（确定性规则兜底）与 `OpenAiCompatiblePlannerAdapter`（兼容 OpenAI Chat Completions / 视觉多模态，强制 `3000ms` 硬超时，超时或未配置外部模型时自动降级并明确标记 `DEGRADED_FALLBACK`，绝不阻塞业务）。
- **6 个只读工具白名单（`AgentToolRegistry`）**：`inspect_pending_queue`、`diagnose_notice_anomalies`、`analyze_capacity_drift`、`inspect_collection_health`、`resolve_classroom_catalog`、`preview_publish_impact`（全程 `@Transactional(readOnly = true)`，不含 `posId`、幂等键及个人凭据）。
- **强制人机协同确认（HITL）与安全防线**：Agent 仅可生成 `ActionProposal` 动作草案，严禁自主执行任何写库/发布/停用操作；人工确认通过后通过原有受保护 UseCase（`IF-A-07a/b`、`IF-A-08`、`IF-A-09`、`IF-A-10d`）落库并全量写入 `resource_audit_log`。Prompt 注入拦截直接终止会话并记录 `SECURITY` 审计日志。
- **接口与前端入口**：
  - `GET /api/v1/resource/copilot/capabilities`
  - `POST /api/v1/resource/copilot/sessions`、`GET /api/v1/resource/copilot/sessions`、`GET /api/v1/resource/copilot/sessions/{sessionId}`
  - `POST /api/v1/resource/copilot/sessions/{sessionId}/proposals/{proposalId}/confirm`
  - `POST /api/v1/resource/copilot/sessions/{sessionId}/proposals/{proposalId}/reject`
  - 前端路由：`/admin/resource/agent`（`frontend/src/modules/a/views/ResourceCopilotView.vue`）
- **配置项（均可选，无外部密钥也可全功能运行）**：`RESOURCE_AGENT_ENABLED`（默认 `true`）、`RESOURCE_AGENT_DEFAULT_PLANNER`（默认 `AUTO`）、`RESOURCE_AGENT_WORK_DIR`（默认 `./data/agent`，落盘 `sessions.json`，零 Flyway 迁移侵入）、`RESOURCE_AGENT_LLM_BASE_URL`、`RESOURCE_AGENT_LLM_API_KEY`、`RESOURCE_AGENT_LLM_MODEL`（默认 `gpt-4o-mini`）、`RESOURCE_AGENT_TIMEOUT_MS`（默认 `3000`）、`RESOURCE_AGENT_MAX_STEPS`（默认 `4`）、`RESOURCE_AGENT_PROMPT_VERSION`（默认 `RESOURCE-COPILOT-V1.0`）。
- **测试覆盖**：`ResourceCopilotAgentTest`（9 组集成/安全/HITL/连续行修正/跨楼栋过滤/模拟超时降级用例）与前端 `copilotRules.test.ts`、`copilotApi.test.ts`。
