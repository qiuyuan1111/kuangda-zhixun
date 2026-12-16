# seatmap-service（模块 D：座位分布与数字孪生）

- 技术栈：Java / Spring Boot
- 端口：8084
- 接口契约：`contracts/openapi/module-d.yaml`
- 数据库：`database/seatmap/migration/`（`campus_seatmap`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：布局投影、四态归约与 SSE、座位图查询、反馈上下文令牌 AEAD、历史回放；SSE 使用 Fetch+Bearer、断线重取快照。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/seatmap/` 新迁移。
