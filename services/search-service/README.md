# search-service（模块 C：智能查询与推荐）

- 技术栈：Java / Spring Boot
- 端口：8083
- 接口契约：`contracts/openapi/module-c.yaml`
- 数据库：`database/search/migration/`（`campus_search`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：投影、候选查询、四态可用性计数、潮汐、配额与推荐凭证、Agent/ASR 适配；严格按 `module-c.yaml` 与组内冻结潮汐/TTL 口径实现。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/search/` 新迁移。

## 交付文档

- [docs/C-A-eligibility-contract.md](docs/C-A-eligibility-contract.md)：C-A 接口契约（模块 A 二态开放清单与关闭状态接入，TASK-71302929 / Issue #135），含字段映射、过滤顺序与异常码清单。
