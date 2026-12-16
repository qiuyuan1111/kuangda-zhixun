# governance-service（模块 E：反馈与治理）

- 技术栈：Java / Spring Boot
- 端口：8085
- 接口契约：`contracts/openapi/module-e.yaml`
- 数据库：`database/governance/migration/`（`campus_governance`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：反馈工单、限制聚合、人工移交回执、健康规则、报告快照与 Word 报告；不修改 A/B 权威数据。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/governance/` 新迁移。
