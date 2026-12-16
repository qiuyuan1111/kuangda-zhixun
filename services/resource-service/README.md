# resource-service（模块 A：资源与公告管理）

- 技术栈：Java / Spring Boot
- 端口：8081
- 接口契约：`contracts/openapi/module-a.yaml`
- 数据库：`database/resource/migration/`（`campus_resource`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：模块 A 的采集任务、Excel 解析、公告审核、资格/布局维护、管理扩展端点与 Outbox 事件；不得访问其他模块数据库。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/resource/` 新迁移。
