# governance-service（模块 E：反馈与治理）

- 技术栈：Java / Spring Boot
- 端口：8085
- 接口契约：`contracts/openapi/module-e.yaml`
- 数据库：`database/governance/migration/`（`campus_governance`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：反馈工单、限制聚合、人工移交回执、健康规则、报告快照与 Word 报告；不修改 A/B 权威数据。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/governance/` 新迁移。

## 已实现切片（IF-E-01）

`POST /api/v1/governance/feedbacks`（`TASK-71279114` / Issue #7）：

- 认证：`Bearer` 令牌占位实现（`campus.governance.auth.tokens`，仅本地/测试；生产需替换为统一认证解析）。要求 `STUDENT` 角色。
- 幂等：先鉴权与参数校验，再按 `caller_id + POST:feedbacks + Idempotency-Key` 查询；请求摘要为 `{ctx,type,description}` 规范化 JSON 的 SHA-256。同摘要返回原结果，不同摘要返回 `409/40901`；精确重试优先于上下文过期校验。
- 上下文：`v1.<base64url nonce>.<base64url AES-256-GCM 密文+tag>`，AAD 为 `campus-feedback-ctx/v1`；校验 `aud=E`、10 分钟有效期、`userId` 与认证主体一致、布局版本/时段/日期等字段。密钥由 `GOVERNANCE_FEEDBACK_CONTEXT_KEY`（32 字节 Base64）提供，需与 D 模块联合评审后配置。
- 开放资格：首次提交调用 A `IF-A-02`（`GET /api/v1/resource/rooms/{roomId}/eligibility?date=&slot=`），使用 `GOVERNANCE_SERVICE_TOKEN`；连接超时 200ms，总预算可配置，瞬时网络/503 在预算内最多重试 1 次。`UNAVAILABLE -> 403/40302`，依赖异常 -> `503/50301`。
- 落库：同一事务写入 `idempotency_record`、`feedback_ticket`、`ticket_audit_log`；工单号规则 `FB-YYYYMMDD-<16位大写十六进制>`（UTC 日期）；不触发座位限制。
- 契约对齐说明：D 签发的上下文需包含 `date`、`slot` 供 A 资格核验；`observedAt/source` 可为空依赖新迁移 `V20261217_009__allow_null_feedback_observation.sql`，该迁移已由组长于 2026-12-16 确认（记录见 PR #13），尚未在真实 MySQL 执行。

## 已实现切片（US-E-007 / TASK-71279132）

Word 运营报告生成与 DOCX 模板导出（Issue #344）：

- `POST /api/v1/governance/reports`（IF-E-07a）：仅 `GOVERNANCE_ADMIN`；支持结构化 `from/to/roomId` 或自然语言 `prompt`（解析 ISO 日期与 `roomId=`/`教室` 标识；无法解析或无范围返回 `400/40001`）；校验 `from<=to`，同 `Idempotency-Key` 同请求重放原结果、异请求 `409/40901`。生产默认异步（`campus.governance.report.async-enabled=true`）：校验通过后落库 `PENDING` 并返回 `PENDING`，由 `ReportTaskWorker` 在有界 `reportExecutor` 中 CAS 领取（`PENDING→RUNNING`）、生成快照与 DOCX、写私有存储并更新为 `SUCCESS/FAILED`，失败记录脱敏 `error_message`；定时恢复扫描重新调度 `PENDING` 并回收超时 `RUNNING`。测试/兼容模式可设 `async-enabled=false` 保持同步返回 `SUCCESS`。
- 统计口径：按范围（`feedback_ticket.created_at` / `health_event.occurred_at`）与 `roomId` 过滤，统计工单总数/按状态/按类型/已修复数、健康事件总数/按状态/按来源/按类型；保存 `report_snapshot`（statistics、source_records、missing_data_notes、snapshot_hash）。
- 缺失数据：范围内无工单或无健康事件时，快照 `missing_data_notes` 与 DOCX 均明确写“无记录（所选范围内无…数据）”，不编造数据。
- DOCX 导出：`ReportDocxExporter` 用 ZIP/OOXML 生成含标题、报告编号、统计范围、工单与健康事件统计、缺失说明、数据来源与生成时间的 `.docx`；`ReportFileStorage` 抽象支持 `local` 私有目录（默认）与 `obs` 私有桶（禁止公开桶/公开对象），写入记录 `object_key/file_hash`（SHA-256）。
- `GET /api/v1/governance/reports/{id}`（IF-E-07b）：仅报告 requester 本人可读，返回 `reportId/status/createdAt`；`SUCCESS` 时返回短期授权下载链接 `downloadUrl`（`expires` + HMAC-SHA256 `signature`，默认 5 分钟，密钥仅环境注入），其他状态不返回。
- `GET /api/v1/governance/reports/{id}/download?expires=&signature=`（IF-E-07c，组长 2026-12-25 授权新增）：需同时携带同一请求人的 `GOVERNANCE_ADMIN` Bearer 令牌与有效签名；下载时再次鉴权，校验签名/过期/任务归属/成功状态，读取私有存储并校验 SHA-256 后以 `application/vnd.openxmlformats-officedocument.wordprocessingml.document` 流返回（`Content-Disposition: attachment`、`Cache-Control: no-store`）；未认证 401、参数缺失 400、越权/篡改/过期 403、任务不存在 404、未成功 409。
## 已实现切片（US-E-006 / TASK-71279129）

健康事件落库、去重合并与查询追踪（Issue #340）：

- `HealthDiagnosisService.recordSignal(HealthSignal)`：接收 A `health.notice` / B `monitor.invalid` 语义的异常与恢复信号（来源、类型、作用域键、JSON 作用域、房间、严重度、发生/最后有效/恢复时间校验）；同一 `sourceModule + healthType + scopeKey` 的 `OPEN` 事件再次上报时合并更新原事件并追加 `DEDUP_MERGE` 日志（不新增事件）；恢复信号（`healthType=RECOVERED` 或带 `recoveredAt`）将匹配的 `OPEN` 事件置为 `RECOVERED` 并写 `RECOVER` 日志；恢复后再次异常上报创建新事件。
- `GET /api/v1/governance/health-events`（E-API-20）：`GOVERNANCE_ADMIN` 分页筛选（`page/pageSize/roomId/status`），返回 `items[eventId,sourceModule,healthType,status,occurredAt,detectedAt]`、`page`、`pageSize`、`total`。
- `GET /api/v1/governance/health-events/{eventId}`（E-API-21）：返回事件 `eventId/healthType/status` 与日志 `logs[action,occurredAt,evidence]`，证据为 JSON 对象。
- `HealthRulePolicy`：默认超时停更阈值 T=90 秒的纯策略判定（`isStale(lastValidAt, now)`）；并支持 `campus.governance.health.stale-thresholds` 按故障类别/来源覆盖阈值。
- Kafka 消费（`HealthEventMessageListener`，`campus.governance.health.kafka-enabled=true` 开启）：消费 A `campus.health.notice.v1`（health.notice）与 B `campus.monitor.invalid.v1`（monitor.invalid），映射为 `HealthSignal` 写入健康事件（含恢复信号），通过 `inbox_event` 按 `consumerGroup+sourceModule+eventId` 去重；未开启/无 Kafka 时测试与本地可继续使用内部 `recordSignal`。
- FR-E-009 定时巡检框架：`HealthPatrolScheduler`（`campus.governance.health.patrol-enabled=true` 开启，`@Scheduled` 定时执行）→ `HealthPatrolService` → 已注册的 `HealthPatrolProbe` 探针（`domain.port.HealthPatrolProbe`）→ `HealthDiagnosisService.recordSignalInTransaction` 落库；探针异常被隔离记录，非法信号跳过并告警。A 模块 HTTP 探针 `ResourceHealthPatrolProbe`（`patrol-a-enabled=true`，调用 A-API-29/30）与 B 模块 HTTP 探针 `MonitorHealthPatrolProbe`（`patrol-b-enabled=true`，调用 B-HEALTH-01 `/api/v1/monitor/health/rooms`）均仅使用 SERVICE_E 令牌；探针均带本地 HTTP 桩测试。
- 测试数据：`database/governance/testdata/demo_seed_governance.sql` 提供可重复执行的 E 模块演示/测试数据（仅隔离测试库使用）。
## 已实现切片（US-E-003 / TASK-71279120）

管理员工单受理与状态流转（Issue #328），要求 `GOVERNANCE_ADMIN` 角色：

- `GET /api/v1/governance/tickets`（E-API-08）：按 `page/pageSize/roomId/status/type` 分页筛选，返回契约字段 `ticketNo/status/type/description/roomId/posId/layoutVersion/version/createdAt/observedAt/source`；无有效观测的工单 `observedAt/source` 返回 `null`（字段保留）。
- `GET /api/v1/governance/tickets/{ticketNo}`（E-API-09）：返回工单、审计明细（`action/operatorId/occurredAt/conclusion`）与核实证据（`evidenceId/description`）；无有效观测时 `observedAt/source` 返回 `null`。
- `POST /api/v1/governance/tickets/{ticketNo}/accept`（E-API-10）：仅 `PENDING→PROCESSING`，记录 `handler_id`、审计与幂等。
- `POST /api/v1/governance/tickets/{ticketNo}/verify`（E-API-11）：记录 `affectsUse/conclusion/evidence`；响应返回 `ticketNo/status/version/conditionId`（`affectsUse=true` 时 `conditionId` 为本次生成的故障项编号，`false` 时为 `null`）；`affectsUse=true` 时创建 `seat_restriction_case`、原子更新 `seat_restriction` 聚合、原子递增 `restriction_snapshot_state` 并同事务写 `outbox_event`（`restriction.changed`）；`false` 时不创建限制；同一工单仅允许核实一次，重复核实返回 `409/40901`。
- `POST /api/v1/governance/tickets/{ticketNo}/repair`（E-API-12）：仅解除指定故障项；全部活动故障清零才解除 `seat_restriction` 限制，并写 `outbox_event`；不改写 B 观测。
- `POST /api/v1/governance/tickets/{ticketNo}/layout-mapping`（E-API-16）：保留工单原布局/位置；可靠映射写 `CONFIRMED` 并记录 `new_pos_id`，不可靠映射写 `PENDING` 且工单标记 `MANUAL_REVIEW`。
- 所有写接口校验 `Idempotency-Key`（同键同请求重放、同键异请求 `409/40901`）与版本乐观锁（`409/40901`）；参数错误 `400/40001`、不存在 `404/40401`、非管理员 `403/40301`、未认证 `401/40101`。
- 本切片不包含 `close/handover`（US-E-004）、`restrictions` 对外接口（US-E-005）；外部维修接口 IF-E-05/IF-E-06 见后续切片；测试使用 H2 兼容 schema 与 `test-governance-admin-token` 占位令牌，真实 MySQL/outbox 投递/联调尚未验证。
## 已实现切片（IF-E-02）

`GET /api/v1/governance/feedbacks/mine`（`TASK-71279117` / Issue #323）：

- 认证：`Bearer` 令牌占位实现要求 `STUDENT` 角色；只按认证主体 `student_id` 过滤，不接受客户端传入用户标识。
- 查询参数：`page` 默认 1 且 `>=1`；`pageSize` 默认 20 且 `1..100`；`status` 可选，仅接受 `PENDING/PROCESSING/MANUAL_REVIEW/REPAIRED/CLOSED`；非法参数返回 `400/40001`。
- 响应：`items[{ticketNo,status,type,description,createdAt,updatedAt}]、page、pageSize、total`；不返回 `room_id`、`pos_id`、`layout_version`、`student_id`、审计或证据信息。
- 排序：按 `created_at DESC, ticket_no DESC` 稳定排序；支持分页并返回本人（或过滤后）总数。
- 定位：冻结契约仅定义学生列表接口 IF-E-02，未定义学生端单条详情接口；本切片不新增契约外接口。

## 已实现切片（US-E-005 / TASK-71279126）

C/D 推荐限制同步快照（Issue #336）：

- `GET /api/v1/governance/restrictions`（IF-E-03）：仅 `SERVICE_C`/`SERVICE_D` 可访问；按必填 `roomId`、`layoutVersion` 返回当前生效限制快照 `items[{roomId,posId,layoutVersion,restricted,reason,version,updatedAt}]`、`roomId`、`layoutVersion`、`snapshotVersion`、`asOf`。
- 仅返回 `restricted=true` 的生效限制，已解除限制不返回；`items=[]` 表示已确认无生效限制。
- 快照水位读取 `restriction_snapshot_state`，与核实（`verify`）和修复（`repair`）同事务递增；无快照水位记录时返回 `503/50301`，不得将未知视作无故障。
- `restriction.changed` outbox 载荷的 `snapshotVersion` 与快照接口水位一致；核实/修复仍由既有管理员工单接口完成。
- 外部维修接口 IF-E-05/IF-E-06 已由后续切片补齐（见下方“外部维修接口”）；测试占位新增 `test-service-c-token`/`test-service-d-token` 仅用于测试配置。

## 已实现切片（US-E-004 / TASK-71279123）

工单处置留痕与公告错误人工移交（Issue #332）：

- `POST /api/v1/governance/tickets/{ticketNo}/close`（E-API-13）：`GOVERNANCE_ADMIN` 关闭工单，强制校验 `conclusion`、`closeReason` 与版本，写入结论/关闭原因/关闭时间/受理人（缺省为关闭操作人）与 `CLOSE` 审计；关闭不等于修复，不修改 `seat_restriction`/`seat_restriction_case` 限制状态；工单存在活动故障项时禁止关闭（`409/40901`，须先 repair 解除故障后再关闭）。
- `POST /api/v1/governance/tickets/{ticketNo}/handover`（E-API-14）：`GOVERNANCE_ADMIN` 登记公告错误人工移交，校验 `noticeVersion <= 36`、`date`（LocalDate）、`slot`、`evidence`，写入 `ticket_transfer`（按原工单唯一，保留教室/日期节次/原公告版本/核实依据，`expected_ticket_version` 记录移交时期望工单版本）；重复移交复用同一条 `PENDING` 移交记录（锁定工单与移交记录并按移交版本乐观更新），已 `COMPLETED` 后再次移交返回 `409/40901`。
- `POST /api/v1/governance/tickets/{ticketNo}/handover-receipt`（E-API-15）：仅 `SERVICE_A` 回执，锁定工单与移交记录，校验请求版本与工单当前版本及移交期望版本一致，登记 `receiverId/receivedAt/conclusion/newNoticeVersion`，移交状态置为 `COMPLETED`（更新时原子校验移交版本与工单期望版本）；版本冲突返回 `409/40901` 且不覆盖、不写成功审计。
- 写接口均支持 `Idempotency-Key`（同键同请求重放、同键异请求 `409/40901`）；本切片不实际调用 A 服务 HTTP，A-API-23 联调在跨模块集成阶段验证；测试占位新增 `test-service-a-token`（`SERVICE_A`）仅用于 `application-test.yml`。

## 已实现切片（US-E-008 / TASK-71279134、TASK-71279135）

同座位重复反馈关联与布局版本隔离（Issue 待关联，FR-E-007 / TC-E-011）：

- 识别规则（TASK-71279134 交付口径）：仅当两条工单满足 **同一教室 `room_id` + 同一布局版本 `layout_version` + 同一内部位置 `pos_id` + 同一问题类型 `problem_type`**，且 `created_at` 相差不超过可配置时间窗 `campus.governance.relation-window`（默认 `24h`，环境变量 `GOVERNANCE_RELATION_WINDOW`）时，才建立 `ticket_relation` 候选关联；跨布局版本、不同位置、不同教室、不同问题类型一律不关联，绝不自动合并或删除原工单。时间窗为可配置参数，调整需在变更记录中说明。
- `GET /api/v1/governance/tickets/{ticketNo}/relations`（E-API-17，仅 `GOVERNANCE_ADMIN`）：按上述规则计算并在同一事务内幂等补齐 `PENDING` 关联（工单号按字典序 `ticket_no < related_ticket_no` 规范化，`relation_type=SAME_SEAT_SAME_TYPE`），返回 `items[{relationId, relatedTicketNo, status}]`，重复查询不重复写入；工单不存在返回 `404/40401`。
- `POST /api/v1/governance/relations/{relationId}/decision`（E-API-18，仅 `GOVERNANCE_ADMIN`，必填 `Idempotency-Key`）：`action=CONFIRM|REJECT` 将 `PENDING` 关联置为 `CONFIRMED|REJECTED`，记录 `operator_id/confirmed_at`，对关联双方工单写入 `RELATION_CONFIRMED`/`RELATION_REJECTED` 审计（含操作人、时间、结论与关联快照）；仅 `PENDING` 可处置，重复处置或同键异请求返回 `409/40901`，同键同请求重放原结果；不修改或删除任何工单。
- 已知口径：V0.2 冻结契约未给出时间窗数值，当前实现默认 `PT24H` 且可配置，如评审要求其他值仅需调整配置并记录变更。

## 已实现切片（US-E-009 / TASK-71279137、TASK-71279138）

故障与异常分类统计（FR-E-008 / TC-E-012）：

- 聚合口径（TASK-71279137 交付口径）：`GET /api/v1/governance/statistics`（E-API-19，仅 `GOVERNANCE_ADMIN`）按 `groupBy` 聚合 `feedback_ticket`：`roomId -> room_id`、`type -> problem_type`、`status -> ticket_status`；可选 `roomId` 精确过滤；时间范围 `from`/`to` 为 ISO-8601 带时区 date-time，按 `created_at` 闭区间 `[from, to]` 过滤；`from > to`、非法枚举、缺 `groupBy` 或非法时间返回 `400/40001`；`items` 按 `key` 升序，`key` 取原始字段值（教室 ID、`DAMAGED/FACILITY/STATE_MISMATCH`、`PENDING/PROCESSING/MANUAL_REVIEW/REPAIRED/CLOSED`）。
- 响应 `data[{snapshotAt, items[{key,count}]}]`，`snapshotAt` 为统计读取时刻（UTC ISO-8601）；统计在单个事务内完成分组计数并复核 `sum(count) == 明细总数`，不一致时返回 `500/50001` 而不输出错误统计（TASK-71279138 内置一致性校验）。
- `TcE012AcceptanceTest` 对账：三种 `groupBy` 与过滤组合的统计结果逐项比对工单列表明细与源表 SQL 计数，一致率 100%。

## 配置与验证

本地需配置数据库、测试/运行令牌与上下文密钥，密钥与口令仅放在本机环境变量或系统凭据管理器中，不提交仓库：

```bash
cd services/governance-service
mvn test
```

测试使用 H2（MySQL 兼容模式）与本地 HTTP 桩，不连接真实 MySQL、A 服务或 CodeArts。真实 MySQL/Flyway、A/D 联调、限流与生产认证尚未验证。

## 已实现切片（IF-E-05 / IF-E-06 外部维修接口）

- `GET /open/v1/seat-conditions?roomId=&from=&to=`（IF-E-05，仅 `EXTERNAL` 角色且令牌 `allowed-rooms` 包含 `roomId`）：按 `seat_restriction_case` 已核实记录与时间区间返回座位完好状态时间线——已核实故障区间返回 `condition=FAULTY` 及授权 `conditionId`/`faultType`，管理员确认修复后返回 `condition=GOOD`（`conditionId/faultType=null`）；没有核实记录不推断 `GOOD`（结果为空）；`seatLabel` 通过 A `IF-A-03` 布局行列映射生成（A 不可用时使用不可逆摘要标签），不返回内部 `posId`、工单号或学生信息；`from > to`/非法时间返回 `400/40001`，未授权教室返回 `403/40301`。
- `POST /open/v1/seat-conditions/{conditionId}/repaired`（IF-E-06，仅授权 `EXTERNAL`，必填 `Idempotency-Key`）：校验 `conditionId` 存在且属于授权教室、`repairedAt >= verified_at`、工单未处于已修复状态；仅在 `ticket_audit_log` 记录 `EXTERNAL_REPAIR_REPORTED` 审计（含操作人、时间、结论/证据与快照）并写幂等记录，**不修改 `seat_restriction`/`seat_restriction_case`，不写 outbox，不直接解除限制**，须治理管理员核实后按既有 repair 流程解除；同键同请求重放原结果、同键异请求 `409/40901`、已修复/重复回传 `409/40901`。
- 配置：`campus.governance.auth.tokens.<token>.allowed-rooms` 声明外部维修方可访问教室白名单（测试配置 `test-external-token` 授权 `B2-A302`）。

## 事务性发件箱 Kafka 投递（IF-E-04 / restriction.changed）

- `OutboxKafkaRelay`（`campus.governance.outbox.kafka-enabled=true` 开启，默认关闭）：定时轮询 `outbox_event` 中到期 `PENDING` 或租约过期的 `SENDING` 事件，使用 `SENDING + lease_token + 租约时间` CAS 认领后通过 `KafkaTemplate<String,String>` 投递给 `campus.restriction.changed.v1`（key 为 `aggregateKey`，payload 为完整事件信封，broker 确认后标记 `PUBLISHED` 并写 `published_at`）；发送失败按指数退避递增 `retry_count`/`next_retry_at` 并记录 `last_error`，达到 `max-retries` 转 `FAILED`；外部 Kafka I/O 不持有数据库事务。
- 配置：`KAFKA_BOOTSTRAP_SERVERS`（默认 `127.0.0.1:9092`）、`GOVERNANCE_OUTBOX_KAFKA_ENABLED`、`GOVERNANCE_OUTBOX_POLL_INTERVAL_MS`（默认 1000，满足 3 秒同步窗口）、`GOVERNANCE_OUTBOX_BATCH_SIZE`、`GOVERNANCE_OUTBOX_CLAIM_LEASE_SECONDS`、`GOVERNANCE_OUTBOX_MAX_RETRIES`。

## 独立部署与运维说明（TN-E-012）

治理服务可独立部署：源码位于 `services/governance-service/`，数据库迁移位于 `database/governance/migration/`（共 10 个版本，其中 `V20261225_010__add_ticket_query_indexes.sql` 为 E-API-08 列表排序与 E-API-19 类型统计新增查询索引，不改动已有迁移/字段/约束）。运行时依赖 MySQL 8.0（`campus_governance` 库）与 Java 21 JRE，无需 A/B/C/D 服务即可启动（反馈资格核验通过 `RESOURCE_BASE_URL` 调用 A IF-A-02，未配置/不可达时返回 `503/50301`）。

部署步骤（在干净目录验证）：

```bash
# 1. 准备空的独立数据库并执行迁移 SQL（生产可由 Flyway 执行；当前版本 FLYWAY_ENABLED=false 仅表示由 DBA 预建）
mysql -h <MYSQL_HOST> -P <PORT> -u <ADMIN_USER> -p -e "CREATE DATABASE campus_governance CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;"
for f in database/governance/migration/V*.sql; do mysql -h <MYSQL_HOST> -P <PORT> -u <ADMIN_USER> -p campus_governance < "$f"; done

# 2. 构建与启动（密钥仅通过环境变量提供，不写入仓库）
cd services/governance-service
mvn -DskipTests package
JAVA_HOME=<jdk21> java -Xmx768m -jar target/governance-service-0.1.0-SNAPSHOT.jar
```

必需环境变量与配置清单：

| 配置项 / 环境变量 | 说明 | 默认 |
|---|---|---|
| `SERVER_ADDRESS` / `SERVER_PORT` | 监听地址与端口 | `0.0.0.0` / `8085` |
| `MYSQL_HOST` / `MYSQL_PORT` | 独立治理库 MySQL 地址 | `127.0.0.1` / `3306` |
| `GOVERNANCE_DB_NAME` / `GOVERNANCE_DB_USER` / `GOVERNANCE_DB_PASSWORD` | 独立治理库库名与专用账号（只连 `campus_governance`） | `campus_governance` / `svc_governance_app` / 空 |
| `GOVERNANCE_FEEDBACK_CONTEXT_KEY` | 与模块 D 联合评审的 32 字节 Base64 AES-256-GCM 上下文密钥 | 空 |
| `GOVERNANCE_SERVICE_TOKEN` | 调用 A `IF-A-02` 的服务令牌 | 空 |
| `RESOURCE_BASE_URL` / `RESOURCE_ELIGIBILITY_BUDGET_MS` | A 服务地址与资格核验总预算 | `http://127.0.0.1:8081` / `1000` |
| `GOVERNANCE_RELATION_WINDOW` | 同座位重复反馈关联时间窗（ISO-8601 时长） | `24h` |
| `GOVERNANCE_HEALTH_STALE_SECONDS` | 健康超时停更阈值 T（秒） | `90` |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka 地址（Outbox 投递/健康事件消费） | `127.0.0.1:9092` |
| `GOVERNANCE_OUTBOX_KAFKA_ENABLED` / `GOVERNANCE_HEALTH_KAFKA_ENABLED` | 开启 restriction.changed Outbox 投递中继 / A、B 健康事件 Kafka 消费 | `false` |
| `GOVERNANCE_KAFKA_GROUP_ID` | 健康事件消费组 | `campus-e-governance-v1` |
| `GOVERNANCE_HEALTH_NOTICE_TOPIC` / `GOVERNANCE_MONITOR_INVALID_TOPIC` | 健康事件订阅 Topic | `campus.health.notice.v1` / `campus.monitor.invalid.v1` |
| `GOVERNANCE_HEALTH_PATROL_ENABLED` / `GOVERNANCE_HEALTH_PATROL_INTERVAL_MS` / `GOVERNANCE_HEALTH_PATROL_INITIAL_DELAY_MS` | FR-E-009 定时巡检开关与间隔（需注册 HealthPatrolProbe） | `false` / `5000` / `5000` |
| `GOVERNANCE_HEALTH_PATROL_A_ENABLED` | 启用 A 模块健康巡检 HTTP 探针（调用 A-API-29/30，需 `RESOURCE_BASE_URL` 与具备 SERVICE_E 角色的服务令牌） | `false` |
| `GOVERNANCE_HEALTH_PATROL_B_ENABLED` / `MONITOR_BASE_URL` | 启用 B 模块健康巡检 HTTP 探针与 B 服务基地址（调用 B-HEALTH-01，需 SERVICE_E 令牌） | `false` / `http://127.0.0.1:8082` |
| `campus.governance.health.stale-thresholds` | 按故障类别/来源覆盖 T 的规则表（配置新增，无需改代码） | 空 |
| `campus.governance.auth.tokens` | 本地/联调 Bearer 令牌占位映射（生产由统一认证/网关替换）；`EXTERNAL` 令牌可配 `allowed-rooms` | 空 |
| `campus.governance.report.template` / `template-version` | Word 报告模板资源位置与版本标识（新增模板仅需新增资源并改配置） | `classpath:report-templates/default-v1.txt` / `V1` |
| `GOVERNANCE_REPORT_STORAGE_TYPE` / `GOVERNANCE_REPORT_STORAGE_DIR` | 报告存储类型 `local`/`obs` 与本地私有目录 | `local` / `target/reports` |
| `GOVERNANCE_REPORT_ASYNC_ENABLED` | 报告异步 worker 开关（默认开启；测试/兼容可关闭为同步） | `true` |
| `GOVERNANCE_REPORT_RECOVERY_INTERVAL_MS` / `GOVERNANCE_REPORT_RUNNING_STALE` | 恢复扫描间隔与 `RUNNING` 超时回收阈值 | `5000` / `10m` |
| `GOVERNANCE_REPORT_DOWNLOAD_TTL` / `GOVERNANCE_REPORT_DOWNLOAD_SECRET` | 短期下载链接有效期与 HMAC 密钥（仅环境注入；未配置时启动生成临时随机密钥并告警） | `5m` / 空 |
| `GOVERNANCE_REPORT_DOWNLOAD_BASE_URL` | 下载链接外部基准地址（空则返回相对路径） | 空 |
| `GOVERNANCE_REPORT_OBS_ENDPOINT` / `GOVERNANCE_REPORT_OBS_BUCKET` / `GOVERNANCE_REPORT_OBS_ACCESS_KEY` / `GOVERNANCE_REPORT_OBS_SECRET_KEY` | OBS 私有桶模式必填项（`storage-type=obs`，仅环境注入；禁止写入仓库/日志） | 空 |
| `GOVERNANCE_REPORT_OBS_CONNECTION_TIMEOUT_MS` / `GOVERNANCE_REPORT_OBS_SOCKET_TIMEOUT_MS` | OBS 客户端连接/读取超时 | `3000` / `10000` |

独立部署复现步骤与检查项（`tools/nfr/e012_deploy_check.py` 可自动执行并输出 `tn-e-012.json`）：

1. 新建独立 MySQL 库并按版本顺序执行 `database/governance/migration/*.sql`，确认 10 个迁移文件全部成功；
2. 以独立端口启动构建产物 JAR，`GET /actuator/health` 返回 `UP`；
3. 使用治理管理员/学生/服务令牌验证关键接口：`/api/v1/governance/tickets`、`/api/v1/governance/tickets/{ticketNo}`、`/api/v1/governance/statistics`、`/api/v1/governance/health-events`、`/api/v1/governance/feedbacks/mine`；
4. 核对源码/迁移/README 部署清单齐套，记录 JAR SHA-256 与迁移清单归档（`tn-e-012.json`）。

已知运维边界：报告默认由进程内有界 `reportExecutor` 异步 worker 生成（任务状态与恢复扫描持久化在 `report_task`，未引入独立 MQ 消费者）；OBS 私有桶适配器已实现并通过模拟客户端单测，但本机无云 AK/SK 未连接真实桶，本地隔离验证使用私有目录存储；生产需注入 OBS/下载签名密钥并确保桶私有；持久化依赖真实 MySQL 主从/备份策略（由部署平台负责）；Kafka Outbox 投递中继（`OutboxKafkaRelay`，默认关闭）与健康事件 Kafka 消费（`HealthEventMessageListener`，默认关闭）已实现，生产按环境变量开启；统一认证解析尚未在本服务内实现，部署时需按架构设计对接。

## NFR 验证工具与证据（TN-E-001 ~ TN-E-012）

`tools/nfr/` 提供可重复执行的 NFR 验证脚本（不参与 `mvn test`，避免长时间压测进入常规质量门禁）：

| 测试 | 工具/用例 | 说明 |
|---|---|---|
| TN-E-001 | `tools/nfr/E001LoadTest.mjs` + `seed_tickets.py` + `eligibility_stub.py` | 10000 工单基数、500 并发虚拟用户、10 分钟首轮独立压测（平均 10s 思考时间抖动、15s 爬坡、前 30s 预热不计）；混比 50% 列表/20% 详情/15% 本人列表/5% 分类统计/10% 反馈提交，列表按典型分页分布；输出 `tn-e-001-report.json` 与逐秒原始统计 CSV；二期 30000 QPS 联合混合压测（含十路视频）随 P1 十路就绪后执行 |
| TN-E-002 | `NfrE002DiagnosisAccuracyTest` | 正常/超时/五类故障 70 样本，分类准确率 100% ≥ 95%，输出混淆矩阵 `tn-e-002.json` |
| TN-E-003 | `NfrE003DetectionLatencyTest` | 四类故障各重复 3 次，故障发生至健康事件生成最大耗时 ≤ 10s，输出 `tn-e-003.json` |
| TN-E-004 | `NfrE004RestrictionSyncLatencyTest` | 核实生效/修复解除至 C/D 限制快照可见耗时 ≤ 3s，快照水位与 outbox 一致，输出 `tn-e-004.json` |
| TN-E-005 | `NfrE005ReportPerformanceTest` + `tools/nfr/e005_e006_real_check.py` | 1000 工单 + 1000 健康事件重复导出 5 次，每次 ≤ 10s；输出 `tn-e-005*.json` |
| TN-E-006 | `NfrE006ReportCorrectnessTest` + `tools/nfr/e005_e006_real_check.py` | 打开 DOCX 逐项对账源表，一致率 100%，空范围显式“无记录”不编造；输出 `tn-e-006*.json` |
| TN-E-007 | `NfrE007ReliabilityTest` + `tools/nfr/e007_restart_drill.mjs` | 重复/并发同键幂等、零脏重复；真实停服重启后已确认工单零丢失、重启后同键重放仍返回原工单；输出 `tn-e-007*.json` |
| TN-E-008 | `NfrE008SecurityAcceptanceTest` | 33 项跨账号/角色/对象级越权用例，拦截率 100%；输出 `tn-e-008.json` |
| TN-E-009 | `NfrE009AuditTraceabilityTest` | 受理→核实→暂停推荐→修复→关闭 + 诊断/恢复全链路审计字段完整率 100%；输出 `tn-e-009.json` |
| TN-E-010 | `NfrE010ExtensibilityTest` | 仅通过配置/模板资源新增故障类别 `POWER_FAILURE`、超时规则（30s）与新 Word 模板 V2，核心代码零修改；输出 `tn-e-010.json` |
| TN-E-011 | `NfrE011LoadIsolationTest` | 核心查询压测并行触发报告导出与健康诊断，核心查询 P95 远低于 300ms SLO、成功率 100%；输出 `tn-e-011.json` |
| TN-E-012 | `tools/nfr/e012_deploy_check.py` | 独立 MySQL 库 + 迁移 + JAR 部署复现清单检查；输出 `tn-e-012.json` |

运行 `mvn test` 执行 TN-E-002~011 的自动化验收用例（证据目录可通过 `-Dnfr.evidence.dir=<path>` 指定）；TN-E-001/005/006/007/012 的真实进程/MySQL 复现脚本见 `tools/nfr/README.md`。

## 编码规范落实（《编程规范说明》V1.0）

模块 E 按工作区《编程规范说明》V1.0（Java 依据阿里巴巴《Java 开发手册》，安全依据腾讯《代码安全指南》，测试依据 Microsoft Unit Testing Best Practices）完成代码规范化，主要落实项如下：

- **命名与常量**：新增 `domain/GovernanceConstants`、`ReportStatus`、`RelationStatus`、`HealthEventStatus`，集中管理分页默认值/上限、字段长度上限、角色码、摘要算法与默认严重度；分页、状态、角色、`SHA-256`、`Bearer ` 等魔法值改用常量/枚举；`ApiResponse.ok(...)` 抽取统一成功信封构造。
- **注释与文档**：全部主代码类型与公共方法、端口接口方法、嵌套请求 DTO/配置类及测试类补充 Javadoc（职责、参数、返回值、业务异常）；测试用例统一补充中文 `@DisplayName` 场景说明。
- **格式与导入**：Java 源码统一 LF、4 空格缩进、行宽 ≤120（DOCX 命名空间 URI 等不可拆分的 XML 文本块除外）；移除未使用/重复导入，修正错误合并行。
- **异常与日志**：收窄 `catch (Exception)` 为 `JsonProcessingException`、`NoSuchAlgorithmException`、`GeneralSecurityException`、`DateTimeParseException` 等具体异常；降级/解析失败路径记录脱敏日志；测试中的 `System.out` 证据输出改为 SLF4J 日志占位符。
- **分层与注入**：保持 `api → application → domain ← infrastructure` 依赖方向；测试类全部由 `@Autowired` 字段注入改为构造器注入（含 `@Qualifier` 线程池注入），主代码配置类集中管理。
- **并发与持久化**：测试不再使用 `Executors` 工厂，新增 `TestThreadPools` 显式创建有界 `ThreadPoolExecutor`（命名线程、有界队列、调用方运行策略）；测试 SQL 全部移除 `SELECT *`，显式列出查询列。
- **测试代码**：JUnit 5 + Mockito + 可注入 `MutableClock`/`Clock`；单元测试类与被测类同包；外部 HTTP/Kafka/存储边界使用替身；NFR 证据结构保持不变。
- **脚本工具**：`tools/nfr/` 下 Python 脚本补充 Google 风格 docstring 与类型标注、移除未使用导入并收窄异常；Python/Node 脚本行宽分别 ≤100 字符且保持 CLI 行为不变。

验证方式：`mvn test`（JDK 21，H2 + 本地桩）共 124 项用例通过；`tools/nfr/*.py` 通过 `python -m py_compile` 语法检查，`tools/nfr/*.mjs` 通过 `node --check` 语法检查。

## 性能耗时日志

治理服务统一输出结构化耗时日志，便于实时观察用户请求与后台任务延迟并定位性能瓶颈（字段遵循 `contracts/common/log_fields.csv`）：

- **所有 HTTP 请求**（`RequestTimingFilter`，事件 `request_timing`）：记录 `method`、`route`（路由模板，不含查询串/请求体/令牌）、`traceId`、`status`、`durationMs`、`outcome`（`SUCCESS`/`DENIED`/`FAILURE`）；覆盖 E-API-08~E-API-26、IF-E-01/02/03/07 等全部 E 接口；
- **学生反馈提交/本人列表**：`event=feedback_submit` / `event=feedback_mine_list` 带 `durationMs`；
- **异步报告任务**（`ReportTaskWorker`）：`event=report_generated` 带 `async=true`、`durationMs`、`outcome`；
- **发件箱 Kafka 中继**（`OutboxKafkaRelay`）：有到期事件时输出 `event=outbox_poll due=... dispatched=... durationMs=...`；
- **健康事件 Kafka 消费**（`HealthEventMessageListener`）：`event=health_kafka_consumed` 带 `durationMs`。

示例查询（本地/容器日志）：`grep 'event=request_timing' governance.log | sort -t= -k8 -nr` 可对比接口耗时；如需慢请求阈值告警可在日志平台按 `durationMs` 聚合。

## 治理效能 Agent（GEA）

E 模块业务运行辅助 Agent（设计见《E 模块治理效能 Agent 设计说明书 V1.0》），面向 `GOVERNANCE_ADMIN`，默认只读查询 + 建议，写操作生成动作提案，必须人工确认后才调用既有 E 写接口（沿用幂等键、版本乐观锁与状态机）。提案确认采用原子认领（`PENDING → EXECUTING → EXECUTED/FAILED`，执行租约 30 秒后可安全接管），并以 `proposalId` 派生的固定幂等键 `agent-<proposalId>` 调用既有写接口，并发确认或写后异常重试由写接口幂等重放原结果，不重复产生副作用。

接口（`AgentController`，`/api/v1/governance/agent`，仅 `GOVERNANCE_ADMIN`）：

- `POST /sessions`：创建会话，返回 `sessionId`；
- `POST /sessions/{sessionId}/messages`：发送消息（`{"message": "..."}`），返回 `intent`、`reply`、`toolCalls`、`degraded` 与可选 `proposal`；
- `GET /sessions/{sessionId}`：查询会话消息、工具调用与提案；
- `POST /proposals/{proposalId}/confirm`：确认动作提案并执行（ACCEPT/VERIFY/REPAIR/CLOSE/HANDOVER/RELATION_CONFIRM/RELATION_REJECT/CREATE_REPORT）；
- `POST /proposals/{proposalId}/reject`：否决提案；
- `GET /tools`：列出可用只读工具（ticket_list/ticket_detail/ticket_stats/health_events/relation_candidates/report_status）；其中 `relation_candidates` 为纯只读预览（候选工单与已有/历史关联记录），不写入 `ticket_relation`，与 `GET /tickets/{ticketNo}/relations` 的幂等补齐行为区分。

实现：`AgentIntentParser`（规则意图与槽位解析）+ `AgentOrchestrator`（感知—决策—行动编排与审计）+ `AgentProposalService`（提案确认/否决）+ `AgentLlmClient`（可选 OpenAI 兼容 LLM，关闭或失败降级规则）+ `JdbcAgentRepository`（会话/消息/工具调用/提案/审计）。迁移：`V20261230_011__add_agent_tables.sql`。管理端页面：`/admin/governance/agent`（治理助手）。

配置（`campus.governance.agent.*`）：`GOVERNANCE_AGENT_ENABLED`（默认 true）、`GOVERNANCE_AGENT_PROPOSAL_TTL`（默认 10m）、`GOVERNANCE_AGENT_LLM_ENABLED`（默认 false）、`GOVERNANCE_AGENT_LLM_TIMEOUT_MS`（默认 3000）、`LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL`。

LLM 数据外发边界：`GOVERNANCE_AGENT_LLM_ENABLED` 默认关闭；启用且配置 `LLM_BASE_URL`/`LLM_API_KEY` 后，管理员消息与规则回复（可能包含工单描述、教室与内部座位标识等业务数据）会发送到所配置的外部 LLM 服务，部署前须确认数据合规。`LLM_API_KEY` 仅通过环境变量注入、不写入仓库；日志只记录状态码/异常类型与追踪标识，不记录提示词、回复内容或密钥；未启用、无密钥、超时或异常时自动降级为规则回复。
