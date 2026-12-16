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

## 配置与验证

本地需配置数据库、测试/运行令牌与上下文密钥，密钥与口令仅放在本机环境变量或系统凭据管理器中，不提交仓库：

```bash
cd services/governance-service
mvn test
```

测试使用 H2（MySQL 兼容模式）与本地 HTTP 桩，不连接真实 MySQL、A 服务或 CodeArts。真实 MySQL/Flyway、A/D 联调、限流与生产认证尚未验证。
