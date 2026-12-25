# 部署脚本目录

正式的构建、备份恢复、发布回滚等脚本在对应实施阶段加入，并遵循 CodeArts 运维流程与审批要求；当前仅作占位，未包含可执行部署脚本。

禁止在脚本中写死密码、token 或云密钥。

## 本地启动脚本（模块 C）

- `run-search.ps1`：读取仓库根目录 `.env` 并注入为当前进程环境变量，再启动 `services/search-service` 的 jar；不会把密钥写入代码或日志。
- 用法：`pwsh deploy/scripts/run-search.ps1`（可加 `-AdditionalConfig <外部配置文件>`）。
- `.env` 不提交，模板见根目录 `.env.example`。

