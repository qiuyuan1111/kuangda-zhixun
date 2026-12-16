# frontend（校园智能寻座平台前端）

- 技术栈：Vue 3 + TypeScript + Vite + Vue Router + Pinia + Element Plus
- 端口：80（容器内由 Nginx 提供静态资源，经统一网关访问后端）
- 接口契约：`contracts/openapi/campus-openapi.yaml`（权威）及各模块 YAML
- 公共契约：`contracts/common/`

要求：学生端移动优先、管理端桌面优先；四态同时使用文字/图标，未知不是 0 空座；禁止学生端显示内部位置 ID；SSE 按 Fetch+Bearer 与断线重取快照实现；内部接口不由浏览器直调。页面、路由、权限和视觉设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。前端代码只放在本目录，不直接连接各服务数据库。
