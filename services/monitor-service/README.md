# monitor-service（模块 B：座位状态智能识别）

- 技术栈：Python / FastAPI（推理 worker 与 HTTP 请求隔离）
- 端口：8082
- 接口契约：`contracts/openapi/module-b.yaml`
- 数据库：`database/monitor/migration/`（`campus_monitor`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：媒体任务、帧/推理 worker、座位映射、四态时序策略、观测记录与事件发布；模型与阈值需经真实验证，不得用未验证模型宣称达标。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/monitor/` 新迁移。
