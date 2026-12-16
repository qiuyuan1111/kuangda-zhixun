# CodeArts 配合说明（初始化阶段）

测试、运维与 CodeArts 自动化设计文档由组长在组内分发，不在本仓库。本仓库只保留开发所需的代码、契约、迁移和接入说明。

## 平台分工

- **GitHub**：唯一代码仓库与权威契约来源；所有代码通过 PR 合入 `develop`，里程碑由 `develop -> main`。
- **CodeArts**：项目管理（Req/Task/Bug）、测试计划（TestPlan）、流水线（PL01–PL04）、部署与环境运维。
- **CodeArts Repo**：仅按需作为流水线的单向镜像；流水线第一步核对 GitHub 与 Repo 的同一提交 SHA。两侧不得作为独立写入源。

## 当前状态

尚未创建流水线、测试计划，也未启动云资源或执行测试。设计文档中的 YAML/CSV 是设计输入，不能直接导入 CodeArts 控制台。

## 实施顺序

1. 代码骨架合入 `develop` 后，在 CodeArts 项目中配置 GitHub → CodeArts Repo 的镜像/导入方式（若套餐不支持自动同步，先规定手工同步并核对 SHA）。
2. 在 CodeArts TestPlan 中按官方模板整理并导入组内冻结测试用例；不要直接把设计包里的预整理 CSV 当官方模板上传。
3. 按组内分发的流水线设计，在控制台手工建立 PL01–PL04；实际执行机、镜像仓库、环境地址和配额按授权再填。
4. PL01 快速检查：PR 提交时先接入最小可执行步骤（仓库 SHA 核对、编译、静态检查、单元测试、契约校验、隔离临时库 Flyway 验证）。未接通 GitHub 状态回传时，由评审人核对同一 SHA 的流水线报告。
5. PL02/PL03/PL04 的部署、隔离数据、夜间回归、性能与验收需要单独审批和资源授权，未批准前不得创建付费资源或动用正式数据库。
6. 所有凭据（SWR、OBS、数据库、通知等）只放在 CodeArts 凭证/密钥管理中，不写入仓库或流水线明文脚本。

## 任务同步自动化

- 任务流：`CodeArts Task → GitHub Issue → 分支/PR → 评审 → develop → 里程碑 PR → main`。
- 默认只保留一个同步入口（组长或其同步脚本/代理），按 `CodeArts Task: TASK-xxx` 查重创建 Issue，避免多人重复创建。
- 组员 AI 默认从 GitHub Issue 获取任务；如直接访问 CodeArts，必须使用各自本机凭据并遵循同一去重规则。
- CodeArts 账号、密码、Token、AK/SK 只放在运行同步脚本的本机环境变量或系统凭据管理器中，仓库只允许出现变量名和说明，不允许出现真实值；不要在执行日志中打印凭据。
- 需要接入的变量按实际 CodeArts API 方式在本地配置，例如 `CODEARTS_BASE_URL`、`CODEARTS_PROJECT_ID`、`CODEARTS_REGION`、`CODEARTS_TOKEN` 或 AK/SK；具体以 CodeArts 控制台授权方式和接口文档为准。若只能用账号密码登录，同样只允许放在本机凭据配置中，且 MFA/验证码需人工完成一次。
- PR 合并后回写 CodeArts Task：PR 链接、提交 SHA、测试/流水线 `run_id` 与真实结果。

## 测试与结果留痕

- 每次执行保存不可变报告、run_id、提交 SHA 与环境标识。
- 结果回写 TestPlan 时先按设计文档做单项目试验，不把本地结果直接伪造成平台结果。
- 任何未执行、失败或阻塞项必须如实记录，不标为通过。
