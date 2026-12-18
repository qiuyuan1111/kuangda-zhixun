# AI 开发约定（所有成员与 AI 工具必读）

你是本仓库的工程助手。开始编码前先阅读本文件、根目录 README、所负责模块的 `services/<service>/README.md`、对应接口契约和数据库迁移。不得凭记忆或自行设计接口/表结构。

每次开始新任务/新会话前，AI 必须先同步并阅读整个团队的最新状态（包括所有成员，不仅组长）：

1. 执行 `git fetch origin develop`，用本地未跟踪的同步检查点记录上次同步的 `origin/develop` SHA（例如 `$(git rev-parse --git-path qoder-last-sync)`，禁止提交仓库）；若检查点不存在，则对比当前分支与 `origin/develop` 的全部差异。
2. 通过 `git log --oneline --decorate <last>..origin/develop` 和 `git diff --name-status <last>..origin/develop` 查看上次同步以来所有成员在 `develop` 上的提交与改动。
3. 将 `origin/develop` 合并（或 rebase）入本人 Feature 分支，再从更新后的 Feature 分支创建或更新当前 Story/Task 分支。
4. 重新阅读 `AGENTS.md`、根目录 `README.md`、`.github` 模板、所负责模块的 `services/<service>/README.md`、`contracts/`、`database/` 及本次所有变更文件后再编码；同步成功后更新检查点，不得提交检查点文件，也不得只依据本地旧规则、个人分支或聊天记忆。
5. 开工前还必须检查并读取组长分发的最新工作区文档相关内容：至少读取与本模块相关的需求、架构/详细设计、测试验收、质量门禁和运维设计（优先读取相对仓库根目录的工作区目录 `../code` 下的最新 docx/zip 文档；成员本机目录布局不同时，以组长在组内通知的实际工作区路径为准）；如工作区路径不存在或文档不明确，先向组长确认；工作区文档不得上传到仓库。

- 所有需要其他成员知晓的规则、模板、契约、迁移或公共说明变更必须先经 PR 合入 `develop`；个人 Feature 分支上的未合并提交只属于本人，其他人无法据此同步，不得假设他人可见。
- 完成上述同步后、开始新任务前，AI 还必须先检查本人 PR 状态：查询作者为本人、已关联本人 Feature/Story/Task 的 PR；若发现已合入目标分支且满足对应层级合并条件的 PR（Task/Story 内部 PR 以质量门禁通过并已合入为准；Feature→develop / develop→main 以非作者批准且已合入为准），立即按 §7 的 AI 回写规则更新对应 CodeArts Task/Story/Feature；若为已批准但未合入，只记录“待合入”；若为 `CHANGES_REQUESTED`，先处理评审意见再开始新任务；已按 PR/commit 回写过的跳过，避免重复。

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

- 开工前 AI 必须先向对应成员请求 CodeArts 访问授权：由成员在本机通过浏览器登录或在环境变量/系统凭据管理器中配置个人凭据，禁止在聊天、Issue、PR、脚本、仓库或日志中传递、回显密码、验证码或 Token。
- 获得授权后，AI 自行到 CodeArts 读取该成员自己的 `Feature → Story → Task`，核实 Task 属于对应 Story、Story 属于该成员的 Feature，并取得真实的 Feature/Story/Task 编号、负责人、验收条件和契约；不得猜测编号，不得读取或操作他人工作项。
- 开始编码前必须确认已有对应 GitHub Issue，且 Issue 中写明 `CodeArts Feature: FEATURE-xxx`、`CodeArts Story: STORY-xxx`、`CodeArts Task: TASK-xxx`。没有 Issue、未获授权或层级不完整不得凭口头或聊天描述直接开工；每位成员只创建和维护自己的 Issue，不得替他人创建。
- 若 CodeArts Task 描述与 `contracts/`、`database/` 冻结迁移或组内冻结设计冲突，立即停止并反馈组长，不得按 Task 描述自行修改契约、迁移或其他模块。
- 一次只完成一个明确的小任务（一个接口、一个用例、一个修复），避免大范围重构。
- 修改前先看现有代码和契约样例；修改后运行该模块可执行的构建、单元测试和静态检查。
- 不得伪造测试结果；未运行或无法运行的测试明确标注“未执行”。
- 测试与回归要求：
  - 代码 PR 必须包含对应单元测试或回归测试；缺陷修复必须补充回归用例；单元测试与验收用例不混算。
  - 按工作区质量门禁执行 PL01/G02：对 PR 当前 SHA 检查代码、契约/生成 SDK 差异、SQL/Flyway 迁移验证、单元测试和静态扫描，无严重/致命问题；失败阻止合并；GitHub 状态回传未接通时，由评审人核对同一 SHA 报告并在 PR 记录核对人和时间；合并产生新 SHA 后不得复用旧报告，须重新验证。
  - 回归测试按工作区流程执行：PL02 合并后在 TEST 部署并执行 12 条烟测/组件集成；PL03 每晚对锁定版本执行常规回归，版本漂移需重跑受影响部分；PL04 阶段验收；每次记录 SHA、用例、报告、缺陷/回归证据，复测使用新 run_id 并保留初次失败证据；未执行或阻塞不得写成通过。
  - 覆盖率核心规则行≥80%、分支≥70%目前是未确认建议，不作为已启用硬门槛；测试工具和覆盖率阈值待确认，不替代业务验收。
- 完成后向用户列出：
  1. 修改的文件；
  2. 对应的接口/需求/表；
  3. 已运行的验证命令和真实结果；
  4. 未完成事项或需要组长决策的问题。

## 6. 提交与 PR

- 分支分层（方案 B）：
  - 个人 Feature 分支：`feature/<模块>-<负责人>`，每人一个、长期保留，作为该成员唯一的个人集成分支；从 `develop` 创建，只能由本人推送；负责人映射见 README。
  - Story 分支：`story/<模块>-<Story编号>`，按需从本人 Feature 分支创建，用于汇集同一 Story 下的多个 Task；Story 完成后向本人 Feature 分支提 PR，合并后删除。
  - Task 分支：`feat/<模块>-<任务>`、`fix/<模块>-<任务>`、`docs/<主题>`、`test/<模块>-<任务>`；从所属 Story 分支创建，单 Task 的 Story 可直接从本人 Feature 分支创建；Task 分支只向所属 Story 分支或本人 Feature 分支提 PR，合并后删除。
- 只有个人 Feature 分支可以向 `develop` 提 PR；禁止 Task/Story 分支直接向 `develop` 提 PR，禁止跨成员、跨模块 feature 分支互相作为 base。PR 目标分支必须符合上述父子关系。
- 个人 Feature 分支向 `develop` 提 PR 前必须同步 `develop` 最新提交，PR 只能包含本人模块目录及对应测试/迁移，不得混入他人或其他模块提交；合并后先把 `origin/develop` 合并回本人 Feature 分支，再继续后续 Story，确保 5 个人的分层分支始终能通过 `develop` 对齐。
- 集成窗口（暂缓执行：是否启用及具体时间由组长另行通知，当前不作为合并硬门禁；以下为启用后的规则）：
  - Task/Story 分支合并入本人 Feature 分支可随时评审与合并，不受窗口限制。
  - 个人 Feature 分支合并到 `develop` 固定每半天一个窗口（具体时间由组长在组内通知）；只合并已就绪的个人 Feature 分支。
  - 窗口前至少 1 小时截止：拟合并的个人 Feature PR 必须已同步最新 `develop`、本模块构建/测试通过、评审通过且所有评审线程已解决；未就绪的顺延至下一窗口，不阻塞其他已就绪 PR。
  - 窗口内按依赖顺序（上游模块优先）逐个 squash 合入 `develop`；若后一个 PR 与已合入变更冲突，由负责人先 rebase/merge 最新 `develop` 后再合入。
  - 窗口结束后 30 分钟内，5 位负责人必须把最新 `origin/develop` 合并回本人 Feature 分支，并同步更新活动中的 Story/Task 分支。
  - 规则、模板、公共说明等文档类共享变更走独立 PR 快速通道（可使用 `docs/` 或 `chore/` 分支直接向 `develop` 提 PR），仍须经审查和质量门禁；契约、迁移、公共库变更不属普通快速通道，须走独立变更 PR 并满足质量门禁、兼容性确认及相关依赖核验；合入后立即通知各成员同步。
- Commit 信息：`feat(a): ...`、`fix(c): ...`、`docs(contract): ...`、`test(b): ...`。
- 禁止直接推送 `main` 或 `develop`；所有改动通过 Pull Request 合入。
- PR 必须填写 `.github/pull_request_template.md`，写明 `CodeArts Feature`、`CodeArts Story`、`CodeArts Task`、负责人、关联 Issue 和目标分支层级，并说明验证方式与影响范围；业务 PR 缺失或层级不匹配不得合并。公共规则/模板/CI 变更等无对应 CodeArts 工作项时，允许填写“不适用（公共变更）”并注明快速通道依据，禁止虚构编号。
- 审查轮值：`A → B → C → D → E → A`（箭头表示“审查人 → 被审查人”）。A(W1shBottle) 默认审查 B(kangjia3483394779-code) 的 PR；B 默认审查 C(yayayay11)；C 默认审查 D(Ye111ow)；D 默认审查 E(qiuyuan1111)；E 默认审查 A(W1shBottle)。轮值审查是默认分工，用于避免重复审查；合并不强制要求批准人必须是轮值表中的指定人，任何非作者的合法 `APPROVED` 均可满足外部审查要求；作者不得批准自己的 PR；Task/Story→本人 Feature 的内部 PR 可在质量门禁通过后由作者/AI 自行合并，Feature→develop 和 develop→main 须有至少 1 个非作者批准后，作者/组长/合并 AI 可执行合并；被审查人按意见修改后优先请求对应审查人复审。
- 合并门禁（AI 合并 PR 必须逐项检查，全部通过才可合并）：
  1. 分支与目标：只允许 Task→Story/本人 Feature、Story→本人 Feature、个人 Feature→develop、develop→main（里程碑）；禁止 Task/Story→develop、跨成员/跨模块 base、直接 push main/develop；共享规则/模板类独立 PR 可走快速通道合入 develop，但不得夹带业务代码；契约/迁移/公共库变更不属普通快速通道，须满足质量门禁与兼容性确认。
  2. 审查：Task/Story→本人 Feature 的内部 PR 不强制非作者批准，质量门禁通过且无未解决评审线程后作者/AI 可自行合并；Feature→develop 和 develop→main 至少 1 个非作者的有效 `APPROVED`，且无未处理 `CHANGES_REQUESTED`、所有 review thread 已 resolved；批准必须绑定当前 head SHA；轮值审查是默认分工，不强制要求批准人必须是轮值指定人；作者不得批准自己的 PR，但满足非作者批准与门禁后可执行合并。
  3. 质量门禁：对 PR 当前 SHA 核对 PL01/G02 结果（代码、契约/生成 SDK 差异、SQL/Flyway 迁移验证、单元测试、静态扫描通过，无严重/致命问题）；失败、空报告或冲突报告阻止合并；GitHub 状态回传未接通时，由评审人核对同一 SHA 的 CodeArts 报告并在 PR 记录核对人和时间；合并产生新 SHA 后必须重新验证/按适用流程补跑，不得复用旧报告；兼容性未确认时停止合并，公共库/契约变更需覆盖依赖服务。
  4. 同步与冲突：PR 必须已同步目标分支最新提交且 mergeable clean；目标分支更新后须先 rebase/merge，旧批准失效需重新评审/验证。
  5. 信息与范围：业务 PR 的模板字段完整（Feature/Story/Task、负责人、关联 Issue、目标分支层级）且与 CodeArts 层级一致；diff 只含本人模块目录及允许的测试/迁移，不含 `contracts/`、`libs/`、`gateway/`、`auth/`、`deploy/`、`.github/`、其他模块、凭据、设计文档或 zip；测试证据真实且对应当前 SHA。公共规则/模板/CI 等共享 PR 走独立快速通道，只允许改动对应的共享文档/模板/CI 配置，不得夹带业务代码，PR 中须明确标注“公共变更快速通道”及负责人、关联 Issue 与 CodeArts 编号的“不适用（公共变更）”说明；契约/迁移/公共库变更按独立变更流程执行，不适用业务 PR 的目录限制豁免，须满足质量门禁与兼容性确认。
  6. 合并方式与清理：Task/Story→Feature/Story 及个人 Feature→develop 使用 squash；develop→main 使用 merge commit 并由组长打 tag；合并后删除临时 Task/Story/规则分支，个人 Feature 分支保留；Feature→develop 合并后负责人尽快把最新 `origin/develop` 合并回本人 Feature 分支。
  7. 集成窗口暂缓：当前不按时间窗口拦截合并，是否启用及时间由组长另行通知。
  8. 执行要求：任一检查不通过不得合并，须列出阻塞项和责任人；不得使用管理员权限绕过保护或跳过评审；Task/Story→本人 Feature 的内部 PR 在满足门禁后可由作者/AI 自行合并；Feature→develop / develop→main 满足非作者批准和门禁后可由作者/组长/合并 AI 合并；作者不得批准自己的 PR；合并后报告合并提交 SHA 和需补跑/重验事项。
- 可以使用 AI 或命令行自动执行 clone、建分支、提交、推送和创建 PR；不得自动绕过评审或质量门禁，不得批准自己的 PR，不得直接推送 `main`/`develop`；Task/Story→本人 Feature 内部 PR 满足门禁后可由作者/AI 合并，Feature→develop / develop→main 须满足非作者批准和门禁后合并。

## 7. CodeArts 任务与自动化边界

- 层级与任务流：`AI 向成员索要授权 → CodeArts Feature（每人一个）→ CodeArts Story → CodeArts Task → 校验层级 → GitHub Issue → 分支/PR → 评审 → 个人 Feature 分支 → develop → 里程碑 PR → main`。
- 层级必须严格：每个 Task 必须挂在一个 Story 下，每个 Story 必须挂在对应成员的 Feature 下，禁止跳过 Story 或 Feature；创建前必须按 `CodeArts Task: TASK-xxx` 搜索去重，同一 Task 只对应一个 Issue。
- 每位成员只创建和维护自己的 Feature/Story/Task 与 GitHub Issue，并保证层级编号、模块、负责人与 PR 信息一致；组长负责审核层级和映射，不得替他人创建 Issue。
- 组员 AI 在开工前必须向该成员请求 CodeArts 访问授权；成员仅在本机完成登录或配置个人凭据，AI 获得授权后自行读取该成员自己的 Feature/Story/Task 并创建/核对对应 GitHub Issue。未获授权或登录失败时必须先停下来请成员在本机授权，不得猜测编号、不得绕过权限、不得使用他人凭据。
- CodeArts 的账号、密码、Token、AK/SK 和项目凭据只能由负责人在本机环境变量或系统凭据管理器中配置，严禁写入仓库、`AGENTS.md`、Issue、PR、脚本、日志或任何提交文件；AI 不得输出、回显或提交这些凭据。
- 合并 PR 后，由该 Task 负责人（或同步入口）把 PR 链接、提交 SHA 和真实测试结果回写到对应 CodeArts Task；未实际运行的测试或流水线不得标记为通过。
- AI 自动回写 CodeArts（仅操作本人工作项）：
  - 每位成员的 AI 在每次开工前和日常定时检查中，检查作者为本人、且关联本人 Feature/Story/Task 的 PR；
  - Task/Story→本人 Feature 的内部 PR 不要求非作者批准：质量门禁通过且已合入后即可回写对应 Task 并推进完成态；
  - Feature→develop / develop→main PR：获得非作者 `APPROVED` 但尚未合入时，只在对应 Task 评论记录 PR 链接、提交 SHA、评审结果和“待合入”，不得提前标记完成；满足非作者批准且已合入目标分支时立即回写并推进完成态；
  - 满足对应层级合并条件且已合入目标分支后，先在 CodeArts 核验 Task 属于 Story、Story 属于本人 Feature，再在 Task 评论补充 PR 链接、commit SHA 和测试证据，并将 Task 推进到项目完成态；Story 下全部 Task 完成后再推进 Story；Feature 下全部 Story 完成且个人 Feature 分支已合入 `develop` 后再推进 Feature；
  - 自动同步必须幂等（按 PR/commit 去重），只使用成员本机授权，不得更新他人工作项，不得在日志、PR、仓库或脚本中写入凭据；
  - PR 缺少或写错 Feature/Story/Task 编号、层级不匹配时不得自动完成，应记录提醒并由负责人修正。
