# CodeArts 配合说明（初始化阶段）

测试、运维与 CodeArts 自动化设计文档由组长在组内分发，不在本仓库。本仓库只保留开发所需的代码、契约、迁移和接入说明。

## 平台分工

- **GitHub**：唯一代码仓库与权威契约来源；代码按 `Task/Story 分支 → 个人 Feature 分支 → develop` 分层 PR 合入，里程碑由 `develop -> main`。
- **CodeArts**：项目管理（Feature / Story / Task / Bug）、测试计划（TestPlan）、流水线（PL01–PL04）、部署与环境运维；每位成员对应一个 Feature，Feature 下建 Story，Story 下建 Task。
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

- 层级与任务流：`AI 向成员索要授权 → CodeArts Feature（每人一个）→ CodeArts Story → CodeArts Task → 校验层级 → GitHub Issue → 分支/PR → 评审 → 个人 Feature 分支 → develop → 里程碑 PR → main`。
- 层级必须严格：每个 Task 必须挂在 Story 下，每个 Story 必须挂在对应成员的 Feature 下；GitHub Issue/PR 必须记录实际的 Feature、Story、Task 编号。
- 每位成员只创建和维护自己的 Feature/Story/Task 及对应 GitHub Issue，不得替他人创建；创建前按 `CodeArts Task: TASK-xxx` 查重，一个 Task 只对应一个 Issue。
- 组员 AI 开工前必须向对应成员请求 CodeArts 访问授权；成员仅在本机通过浏览器登录或配置个人凭据完成授权，AI 获得授权后自行读取该成员自己的 Feature/Story/Task、校验层级并创建或核对 GitHub Issue；未获授权或登录失败时必须停下来请成员在本机授权，禁止在聊天、Issue、PR、仓库或日志中传递、回显凭据，禁止操作他人工作项。
- 每次开工前，AI 还必须先同步整个 `develop`：通过本地未跟踪检查点查看上次同步以来所有成员（不只组长）的提交与改动，将最新 `origin/develop` 合入本人 Feature 分支并重新读取根规则、模板、契约和迁移；需要其他成员知晓的变更必须先经 PR 合入 `develop`。
- CodeArts 账号、密码、Token、AK/SK 只放在成员本机环境变量或系统凭据管理器中，仓库只允许出现变量名和说明，不允许出现真实值；不要在执行日志中打印凭据。
- 需要接入的变量按实际 CodeArts API 方式在本地配置，例如 `CODEARTS_BASE_URL`、`CODEARTS_PROJECT_ID`、`CODEARTS_REGION`、`CODEARTS_TOKEN` 或 AK/SK；具体以 CodeArts 控制台授权方式和接口文档为准。若只能用账号密码登录，同样只允许放在本机凭据配置中，且 MFA/验证码需人工完成一次。
- PR 合并后由对应 Task 负责人（或同步入口）回写 CodeArts：PR 链接、提交 SHA、测试/流水线 `run_id` 与真实结果。
- 成员本人的 AI 自动回写规则：**每次开工前**及日常检查中查看本人 PR 状态；PR 获 `APPROVED` 但未合入时在 Task 记录“待合入”与 PR/commit 信息；合入目标分支并核验 Feature → Story → Task 层级后，补充 PR 链接、commit SHA、测试证据并推进 Task 到完成态，Story/Feature 按全部子项完成情况逐级推进；`CHANGES_REQUESTED` 先处理评审意见。同步必须幂等、只使用成员本机授权、不得操作他人工作项或记录凭据。

## 测试与结果留痕

- 每次执行保存不可变报告、run_id、提交 SHA 与环境标识。
- 结果回写 TestPlan 时先按设计文档做单项目试验，不把本地结果直接伪造成平台结果。
- 任何未执行、失败或阻塞项必须如实记录，不标为通过。
