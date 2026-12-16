# 本地编排目录

用于开发阶段的本地隔离环境编排（MySQL、Redis、Kafka 等）。待各服务骨架建立后由组长统一编写 `docker-compose.yml` 与配置模板，个人不得各自另建一套编排。

注意：

- 本地数据库只用于开发验证，不是正式数据库实施。
- 本地密码和密钥只通过 `.env` 注入，仓库中只保留 `.env.example`。
- 正式 TEST/PERF/DEMO 环境编排与部署由 CodeArts 运维流程管理。
