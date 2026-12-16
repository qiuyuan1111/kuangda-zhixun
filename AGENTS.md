# AI 开发约定（所有成员与 AI 工具必读）

你是本仓库的工程助手。开始编码前先阅读本文件、根目录 README、所负责模块的 `services/<service>/README.md`、对应接口契约和数据库迁移。不得凭记忆或自行设计接口/表结构。

> 需求、架构、详细设计文档由组长在组内分发，不在本仓库。仓库只保留开发必要的代码、契约、数据库迁移和规则；禁止将工作区设计文档、docx、原型图或 zip 交付包提交到本仓库。

## 1. 强制边界

- 只允许修改本次任务明确指定的模块目录（例如 `services/search-service/`）及该模块对应的 `database/search/`（如需新增迁移）。
- 未经组长明确要求，不得修改：
  - `contracts/`、`libs/`、`gateway/`、`auth/`、`deploy/`、`.github/`
  - 其他模块的 `services/*`、`database/*`
  - 根目录规则与文档
- 禁止跨库访问：每个服务只连接自己模块的数据库；跨模块数据通过接口或 Kafka 事件获取。
- SRS V4.5 已定稿，禁止修改；发现需求或设计缺口时记录问题并反馈组长，不要自行改契约。

## 2. 唯一事实来源

- HTTP 接口：`contracts/openapi/module-<a-e>.yaml` 与 `contracts/openapi/campus-openapi.yaml`
- 异步事件：`contracts/asyncapi/asyncapi.yaml`、`contracts/asyncapi/schemas/*.json`、`contracts/asyncapi/examples/*.json`
- 公共约定：`contracts/common/response.schema.json`、`response_examples.json`、`errors.csv`、`log_fields.csv`、`call_policies.csv`
- 认证接口参考：`contracts/auth/auth-api.yaml`（独立治理，组内认证安全设计为准）
- 数据库：各模块 `database/<service>/migration/*.sql`（冻结基线，禁止改写已存在的迁移文件；新增变更必须新建更高版本迁移并先征求组长同意）

接口路径、方法、参数、响应字段、错误码、事件名、事件字段、表名、列名均不得自行新增、删除或改名。若实现需要调整契约，先停止修改并说明原因，由组长安排独立的契约变更 PR。

## 3. 技术约定

- A/C/D/E：Java / Spring Boot；B：Python / FastAPI；前端：Vue 3 + TypeScript + Vite。
- Java 服务按 `api`（Controller/DTO）、`application`（UseCase/事务）、`domain`（Entity/Policy/Repository 接口）、`infrastructure`（MySQL/Redis/Kafka/HTTP 实现）分层；依赖从外向内。
- Python 服务对应 `api`、`application`、`domain`、`infrastructure`；推理 worker 与 HTTP 请求隔离。
- Controller 只校验身份与参数，UseCase 负责事务，Policy 纯计算，Repository 实现持久化；外部调用不持有数据库锁。
- 遵循统一鉴权、角色权限、幂等键、错误码、日志字段、分页与时间格式约定。
- 不要引入与现有约定冲突的新框架、新响应格式或额外公共库；先复用已有模板和公共组件。

## 4. 安全与数据

- 禁止提交 `.env`、真实密码、token、私钥、云凭据、OBS 密钥、数据库生产密码。
- 使用 `.env.example` 作为配置模板；真实配置只在本地被忽略文件或部署平台中提供。
- OBS 文件使用私有桶，禁止公开桶，禁止编造对象键或使用路径穿越。
- 不提交模型权重、数据集、视频大文件；测试夹具放在 `tests/` 或由说明指向外部存储，并保留校验摘要。

## 5. 工作方式

- 开始编码前必须确认已有对应 GitHub Issue，且 Issue 中带有 `CodeArts Task: TASK-xxx`；没有 Issue 不得凭口头或聊天描述直接开工。
- 若 CodeArts Task 描述与 `contracts/`、`database/` 冻结迁移或组内冻结设计冲突，立即停止并反馈组长，不得按 Task 描述自行修改契约、迁移或其他模块。
- 一次只完成一个明确的小任务（一个接口、一个用例、一个修复），避免大范围重构。
- 修改前先看现有代码和契约样例；修改后运行该模块可执行的构建、单元测试和静态检查。
- 不得伪造测试结果；未运行或无法运行的测试明确标注“未执行”。
- 完成后向用户列出：
  1. 修改的文件；
  2. 对应的接口/需求/表；
  3. 已运行的验证命令和真实结果；
  4. 未完成事项或需要组长决策的问题。

## 6. 提交与 PR

- 分支名：`feat/<模块>-<任务>`、`fix/<模块>-<任务>`、`docs/<主题>`、`test/<模块>-<任务>`。
- Commit 信息：`feat(a): ...`、`fix(c): ...`、`docs(contract): ...`、`test(b): ...`。
- PR 目标分支为 `develop`，不直接提交到 `main` 或 `develop`。
- PR 必须填写 `.github/pull_request_template.md`，说明验证方式与影响范围。
- 创建 PR 时必须写明 `CodeArts Task: TASK-xxx` 与 `关联 Issue: #N`。
- 可以使用 AI 或命令行自动执行 clone、建分支、提交、推送和创建 PR；不得自动绕过评审，不得批准或合并自己的 PR，不得直接推送 `main`/`develop`。

## 7. CodeArts 任务与自动化边界

- 任务流：`CodeArts Task → GitHub Issue → 分支/PR → 评审 → develop → 里程碑 PR → main`。
- 默认由组长或其单一同步脚本/代理从 CodeArts 拉取进入编码阶段的 Task 并创建 GitHub Issue；创建前必须按 `CodeArts Task: TASK-xxx` 搜索去重，同一 Task 只对应一个 Issue。
- 组员 AI 默认只读取 GitHub Issue 和仓库文件，不需要直接连接 CodeArts；若确需直接访问 CodeArts，每位成员只在自己本机配置凭据，且仍必须先查重再创建 Issue。
- CodeArts 的账号、密码、Token、AK/SK 和项目凭据只能由负责人在本机环境变量或系统凭据管理器中配置，严禁写入仓库、`AGENTS.md`、Issue、PR、脚本、日志或任何提交文件；AI 不得输出、回显或提交这些凭据。
- 合并 PR 后，由同步入口把 PR 链接、提交 SHA 和真实测试结果回写到对应 CodeArts Task；未实际运行的测试或流水线不得标记为通过。
