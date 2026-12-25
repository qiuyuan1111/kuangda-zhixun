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

- `POST /api/v1/governance/reports`（IF-E-07a）：仅 `GOVERNANCE_ADMIN`；支持结构化 `from/to/roomId` 或自然语言 `prompt`（解析 ISO 日期与 `roomId=`/`教室` 标识；无法解析或无范围返回 `400/40001`）；校验 `from<=to`，同 `Idempotency-Key` 同请求重放原报告、异请求 `409/40901`。
- 统计口径：按范围（`feedback_ticket.created_at` / `health_event.occurred_at`）与 `roomId` 过滤，统计工单总数/按状态/按类型/已修复数、健康事件总数/按状态/按来源/按类型；保存 `report_snapshot`（statistics、source_records、missing_data_notes、snapshot_hash）。
- 缺失数据：范围内无工单或无健康事件时，快照 `missing_data_notes` 与 DOCX 均明确写“无记录（所选范围内无…数据）”，不编造数据。
- DOCX 导出：`ReportDocxExporter` 用 ZIP/OOXML 生成含标题、报告编号、统计范围、工单与健康事件统计、缺失说明、数据来源与生成时间的 `.docx`，写入本地存储目录并记录 `object_key/file_hash`（SHA-256）。
- `GET /api/v1/governance/reports/{id}`（IF-E-07b）：仅报告 requester 本人可读，返回 `reportId/status/createdAt`。
- 契约对齐说明：冻结契约未定义下载 HTTP 路径且未接入 OBS，当前响应不返回可选 `downloadUrl`，DOCX 生成服务与文件哈希已落库；下载接口/私有桶短期链接待组长确认。当前在请求内同步生成并返回 `SUCCESS`，后续可替换异步 worker。
## 已实现切片（US-E-006 / TASK-71279129）

健康事件落库、去重合并与查询追踪（Issue #340）：

- `HealthDiagnosisService.recordSignal(HealthSignal)`：接收 A `health.notice` / B `monitor.invalid` 语义的异常与恢复信号（来源、类型、作用域键、JSON 作用域、房间、严重度、发生/最后有效/恢复时间校验）；同一 `sourceModule + healthType + scopeKey` 的 `OPEN` 事件再次上报时合并更新原事件并追加 `DEDUP_MERGE` 日志（不新增事件）；恢复信号（`healthType=RECOVERED` 或带 `recoveredAt`）将匹配的 `OPEN` 事件置为 `RECOVERED` 并写 `RECOVER` 日志；恢复后再次异常上报创建新事件。
- `GET /api/v1/governance/health-events`（E-API-20）：`GOVERNANCE_ADMIN` 分页筛选（`page/pageSize/roomId/status`），返回 `items[eventId,sourceModule,healthType,status,occurredAt,detectedAt]`、`page`、`pageSize`、`total`。
- `GET /api/v1/governance/health-events/{eventId}`（E-API-21）：返回事件 `eventId/healthType/status` 与日志 `logs[action,occurredAt,evidence]`，证据为 JSON 对象。
- `HealthRulePolicy`：默认超时停更阈值 T=90 秒的纯策略判定（`isStale(lastValidAt, now)`）；Kafka 消费/定时巡检调度器与 A/B 实际信号接入待联调配置。
## 已实现切片（US-E-003 / TASK-71279120）

管理员工单受理与状态流转（Issue #328），要求 `GOVERNANCE_ADMIN` 角色：

- `GET /api/v1/governance/tickets`（E-API-08）：按 `page/pageSize/roomId/status/type` 分页筛选，返回契约字段 `ticketNo/status/type/description/roomId/posId/layoutVersion/version/createdAt/observedAt/source`；无有效观测的工单 `observedAt/source` 返回 `null`（字段保留）。
- `GET /api/v1/governance/tickets/{ticketNo}`（E-API-09）：返回工单、审计明细（`action/operatorId/occurredAt/conclusion`）与核实证据（`evidenceId/description`）；无有效观测时 `observedAt/source` 返回 `null`。
- `POST /api/v1/governance/tickets/{ticketNo}/accept`（E-API-10）：仅 `PENDING→PROCESSING`，记录 `handler_id`、审计与幂等。
- `POST /api/v1/governance/tickets/{ticketNo}/verify`（E-API-11）：记录 `affectsUse/conclusion/evidence`；响应返回 `ticketNo/status/version/conditionId`（`affectsUse=true` 时 `conditionId` 为本次生成的故障项编号，`false` 时为 `null`）；`affectsUse=true` 时创建 `seat_restriction_case`、原子更新 `seat_restriction` 聚合、原子递增 `restriction_snapshot_state` 并同事务写 `outbox_event`（`restriction.changed`）；`false` 时不创建限制；同一工单仅允许核实一次，重复核实返回 `409/40901`。
- `POST /api/v1/governance/tickets/{ticketNo}/repair`（E-API-12）：仅解除指定故障项；全部活动故障清零才解除 `seat_restriction` 限制，并写 `outbox_event`；不改写 B 观测。
- `POST /api/v1/governance/tickets/{ticketNo}/layout-mapping`（E-API-16）：保留工单原布局/位置；可靠映射写 `CONFIRMED` 并记录 `new_pos_id`，不可靠映射写 `PENDING` 且工单标记 `MANUAL_REVIEW`。
- 所有写接口校验 `Idempotency-Key`（同键同请求重放、同键异请求 `409/40901`）与版本乐观锁（`409/40901`）；参数错误 `400/40001`、不存在 `404/40401`、非管理员 `403/40301`、未认证 `401/40101`。
- 本切片不包含 `close/handover`（US-E-004）、`restrictions` 对外接口（US-E-005）及外部维修回传（IF-E-06）；测试使用 H2 兼容 schema 与 `test-governance-admin-token` 占位令牌，真实 MySQL/outbox 投递/联调尚未验证。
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
- 本切片不包含 IF-E-05/IF-E-06 外部维修授权查询与维修回传（工作区详细设计注明 IF-E-06 可选、首版可延期），待后续任务/联调确认；测试占位新增 `test-service-c-token`/`test-service-d-token` 仅用于测试配置。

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
