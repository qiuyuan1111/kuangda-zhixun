# gateway（统一 API 网关）

- 技术栈方向：Spring Cloud Gateway（拟定，实施时按冻结架构与可用依赖验证）
- 端口：8080
- 各服务端口见根目录 `README.md` 模块表，接口契约见 `contracts/openapi/`

职责边界：统一入口、鉴权、路由、限流；与 Nginx 职责分离。Nginx 终止静态资源与入口转发，网关负责 API 路由和鉴权。网关不承担业务逻辑，不直接访问业务数据库。

编码前先读根目录 `AGENTS.md`。网关与跨模块公共改动由组长统一评审。
