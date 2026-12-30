# 矿大智寻 — 校园智能寻座平台

面向校园自习场景，结合深度学习、智能推荐和轻量级数字孪生技术，实现自习室查询、座位状态识别、智能寻座及反馈治理。

## 仓库定位

**GitHub 只保留开发必要文件**：工程骨架、接口与事件契约、数据库 Flyway 迁移、配置模板、协作规则和后续业务代码/测试代码。

需求、架构、详细设计等工作区文档由组长在组内分发，**不提交到本仓库**；本仓库也不存放 zip 交付包、设计文档、原型图、模型权重和数据集。开发时以组内共享的冻结版设计文档、`contracts/` 与 `database/` 为准；SRS V4.5 已定稿，禁止修改。

平台分工：**GitHub 为代码仓库（权威代码与契约），CodeArts 负责运维、部署与测试**；CodeArts Repo 仅按需作流水线单向镜像并核对提交 SHA。

## 目录结构

```text
frontend/                  Vue 3 + TypeScript 前端工程
services/
  resource-service/        A 模块：资源与公告管理（Spring Boot，8081）
  monitor-service/         B 模块：座位状态智能识别（FastAPI，8082）
  search-service/          C 模块：智能查询与推荐（Spring Boot，8083）
  seatmap-service/         D 模块：座位分布与数字孪生（Spring Boot，8084）
  governance-service/      E 模块：反馈与治理（Spring Boot，8085）
auth/                      身份认证与安全（8086）
gateway/                   统一网关（8080）
libs/java-common/          Java 公共技术能力库
libs/python-common/        Python 公共技术能力库
contracts/
  openapi/                 V0.2 冻结 OpenAPI 3.1 契约（campus-openapi.yaml + module-a~e.yaml）
  asyncapi/                V0.2 冻结 AsyncAPI 3.0 事件契约、JSON Schema 与样例
  common/                  统一响应 Schema、错误码、日志字段、调用策略
  auth/                    Auth 接口设计参考（独立治理）
database/
  resource/migration/      A 资源与公告 Flyway 迁移
  monitor/migration/       B 智能识别 Flyway 迁移
  search/migration/        C 查询与推荐 Flyway 迁移
  seatmap/migration/       D 数字孪生 Flyway 迁移
  governance/migration/    E 反馈与治理 Flyway 迁移
  auth/migration/          Auth 逻辑库迁移（另行治理）
tests/
  contract/ integration/ e2e/ performance/
deploy/
  compose/ scripts/ codearts/ local/
  e/                        E 模块华为云部署脚本与云端访问说明（见 deploy/e/README.md）
.github/                   PR/Issue 模板与 CODEOWNERS
```

## 模块与技术栈

| 模块 | 服务目录 | 技术栈 | 端口 | 接口契约 | 数据库迁移 |
|---|---|---|---|---|---|
| A 资源与公告 | `services/resource-service/` | Java / Spring Boot | 8081 | `contracts/openapi/module-a.yaml` | `database/resource/migration/` |
| B 智能识别 | `services/monitor-service/` | Python / FastAPI | 8082 | `contracts/openapi/module-b.yaml` | `database/monitor/migration/` |
| C 查询与推荐 | `services/search-service/` | Java / Spring Boot | 8083 | `contracts/openapi/module-c.yaml` | `database/search/migration/` |
| D 数字孪生 | `services/seatmap-service/` | Java / Spring Boot | 8084 | `contracts/openapi/module-d.yaml` | `database/seatmap/migration/` |
| E 反馈与治理 | `services/governance-service/` | Java / Spring Boot | 8085 | `contracts/openapi/module-e.yaml` | `database/governance/migration/` |
| 前端 | `frontend/` | Vue 3 + TypeScript + Vite | 80 | `contracts/openapi/campus-openapi.yaml` | - |
| 认证 | `auth/` | 见组内认证安全设计 | 8086 | `contracts/auth/auth-api.yaml`（参考骨架） | `database/auth/migration/` |
| 网关 | `gateway/` | Spring Cloud Gateway | 8080 | `contracts/openapi/` | - |

## 分支与协作

- `main`：正式发布基线，只由组长通过 `develop -> main` PR 合入，并打版本 tag。
- `develop`：唯一跨成员集成分支，所有个人 Feature 分支通过 PR 合入 `develop` 对齐；禁止直接 push。
- 个人 Feature 分支：`feature/<模块>-<负责人>`，每人一个、长期保留；从 `develop` 创建，只能由本人推送并定期同步 `develop`。
- Story 分支：`story/<模块>-<Story编号>`，按需从本人 Feature 分支创建，用于汇集同一 Story 下的多个 Task；完成后向本人 Feature 分支提 PR，合并后删除。
- Task 分支：`feat/<模块>-<任务>` / `fix/<模块>-<任务>` / `docs/<主题>` / `test/<模块>-<任务>`，从所属 Story 分支创建，单 Task 的 Story 可直接从本人 Feature 分支创建；只向所属 Story 分支或本人 Feature 分支提 PR，合并后删除。
- 只有个人 Feature 分支可以向 `develop` 提 PR；禁止 Task/Story 分支直接向 `develop` 提 PR，禁止跨成员、跨模块 Feature 分支互相作为 base。
- 个人 Feature 分支向 `develop` 提 PR 前必须同步最新 `develop`，PR 只能包含本人模块目录及对应测试/迁移；合并后先把 `origin/develop` 合并回本人 Feature 分支再继续后续 Story，确保 5 个人始终通过 `develop` 对齐。
- 禁止直接 push 到 `main` 和 `develop`；所有改动通过 Pull Request 合入。

### 负责人与个人 Feature 分支

| 模块 | 负责人（GitHub） | 个人 Feature 分支 |
|---|---|---|
| A 资源与公告 | W1shBottle | `feature/a-W1shBottle` |
| B 智能识别 | kangjia3483394779-code | `feature/b-kangjia3483394779-code` |
| C 查询与推荐 | yayayay11 | `feature/c-yayayay11` |
| D 数字孪生 | Ye111ow | `feature/d-Ye111ow` |
| E 反馈与治理 | qiuyuan1111 | `feature/e-qiuyuan1111` |

每人对应 CodeArts 中唯一一个 Feature；Feature 下按 `Story → Task` 建立工作项，GitHub Issue/PR 必须填写实际 Feature/Story/Task 编号。

### 分层 PR 对齐规则

1. PR 只能向上一级分支提交：Task → Story/本人 Feature，Story → 本人 Feature，个人 Feature → `develop`；不得跨成员、跨模块把他人 Feature 分支作为 base。
2. 个人 Feature 分支向 `develop` 提 PR 前必须同步最新 `develop`，PR 只包含本人模块目录及对应测试/迁移，并通过本模块验证；合并后立即把 `origin/develop` 合并回个人 Feature 分支。
3. `develop` 是唯一跨模块集成点；需要其他模块改动时，等待对方合入 `develop` 后再同步，不得把对方的 Feature 分支合入自己的分支。
4. PR 模板必须填写 `CodeArts Feature`、`CodeArts Story`、`CodeArts Task`、负责人和目标分支层级；业务 PR 缺失或层级不匹配时评审应要求修改；公共规则/模板/CI 变更无对应 CodeArts 工作项时可填“不适用（公共变更）”并注明快速通道依据，禁止虚构编号。
5. 每个成员的 AI 开工前必须同步整个 `develop` 并通过本地未跟踪检查点查看上次同步以来所有成员（不只组长）的提交和改动，再将最新 `origin/develop` 合入本人 Feature 分支并重新读取规则、模板、契约和迁移；需要他人知晓的变更必须先经 PR 合入 `develop`，个人 Feature 分支的未合并提交不能作为他人的同步来源。

### 集成窗口与共享变更（集成窗口暂缓执行）

> 集成窗口暂缓执行：是否启用及具体时间由组长另行通知，当前不作为合并硬门禁。

- Task/Story 分支合并入本人 Feature 分支可随时评审、合并，不受窗口限制。
- 个人 Feature 分支合并到 `develop` 固定每半天一个窗口（具体时间由组长通知）；只合并已就绪的个人 Feature 分支。
- 窗口前至少 1 小时截止：PR 必须已同步最新 `develop`、本模块构建/测试通过、评审通过且所有评审线程已解决；未就绪的顺延至下一窗口，不阻塞其他已就绪 PR。
- 窗口内按依赖顺序（上游模块优先）逐个 squash 合入 `develop`；若后一个 PR 与已合入变更冲突，由负责人先 rebase/merge 最新 `develop` 后再合入。
- 窗口结束后 30 分钟内，5 位负责人必须把最新 `origin/develop` 合并回本人 Feature 分支，并同步更新活动中的 Story/Task 分支。
- 规则、模板、公共说明等文档类共享变更走独立 PR 快速通道（可使用 `docs/` 或 `chore/` 分支直接向 `develop` 提 PR），仍须经审查和质量门禁；契约、迁移、公共库变更不属普通快速通道，须走独立变更 PR 并满足质量门禁、兼容性确认及相关依赖核验；合入后立即通知各成员同步。

### 审查轮值

审查闭环：`A → B → C → D → E → A`，箭头表示“审查人 → 被审查人”。

| 被审查模块 | 被审查人 | 默认审查人 |
|---|---|---|
| A 资源与公告 | W1shBottle | qiuyuan1111（E） |
| B 智能识别 | kangjia3483394779-code | W1shBottle（A） |
| C 查询与推荐 | yayayay11 | kangjia3483394779-code（B） |
| D 数字孪生 | Ye111ow | yayayay11（C） |
| E 反馈与治理 | qiuyuan1111 | Ye111ow（D） |

- 轮值审查是默认分工，用于避免重复审查；合并不强制要求批准人必须是轮值表中的指定人，任何非作者的合法 `APPROVED` 均可满足外部审查要求；
- 被审查人按评审意见修改后，优先请求指定审查人复审；
- 作者不得批准自己的 PR；Task/Story→本人 Feature 的内部 PR 可在质量门禁通过后由作者/AI 自行合并；Feature→develop / develop→main 须至少 1 个非作者批准后，由作者/组长/合并 AI 执行合并。

### 合并门禁（AI 合并原则）

AI 被要求合并 PR 时必须逐项检查，全部通过才可合并；任一不通过就拒绝合并并列出阻塞项：

- 分支目标符合 Task→Story/本人 Feature、Story→本人 Feature、个人 Feature→develop、develop→main（里程碑）层级；禁止 Task/Story→develop 和跨成员/跨模块 base；共享规则/模板 PR 可走快速通道，但不得夹带业务代码；契约/迁移/公共库变更需满足质量门禁和兼容性确认。
- Task/Story→本人 Feature 的内部 PR 不强制非作者批准，质量门禁通过且无未解决评审线程后作者/AI 可自行合并；Feature→develop 和 develop→main 至少 1 个非作者有效 `APPROVED`，无未处理 `CHANGES_REQUESTED`，所有 review thread resolved，批准绑定当前 head SHA；轮值审查是默认分工，不强制批准人必须是轮值指定人；作者不得批准自己的 PR，但满足非作者批准与门禁后可执行合并。
- 当前 SHA 的 PL01/G02 质量门禁通过：代码、契约/生成 SDK 差异、SQL/Flyway 迁移验证、单元测试、静态扫描通过，无严重/致命问题；失败、空报告或冲突报告阻止合并；状态回传未接通时由评审人核对同一 SHA 报告并记录核对人和时间；合并产生新 SHA 后不得复用旧报告，须重新验证；兼容性未确认时停止合并，公共库/契约变更覆盖依赖服务。
- PR 已同步目标分支最新提交且 mergeable clean；目标分支更新后先 rebase/merge 并重新评审/验证。
- 业务 PR 的字段（Feature/Story/Task、负责人、Issue、目标分支层级）完整且与 CodeArts 一致；diff 只包含本人模块目录及允许的测试/迁移，不含公共目录、凭据、设计文档或 zip；测试证据真实且对应当前 SHA。公共规则/模板/CI 共享 PR 走独立快速通道，只允许改动对应共享文档/模板/CI 配置，不得夹带业务代码，PR 中须标注“公共变更快速通道”及“不适用（公共变更）”说明；契约/迁移/公共库变更按独立流程满足质量门禁和兼容性确认。
- Task/Story→Feature/Story 及个人 Feature→develop 用 squash；develop→main 用 merge commit 并打 tag；Task/Story→本人 Feature 的内部 PR 可在门禁通过后由作者/AI 自行合并，Feature→develop 在非作者批准+门禁通过后可由作者/组长/合并 AI 合并；合并后删除临时分支，个人 Feature 分支保留，Feature→develop 合并后负责人尽快同步最新 develop。
- 集成窗口暂缓，不按时间窗口拦截；执行合并不得使用管理员权限绕过保护或跳过评审，合并后报告新 SHA 和需补跑验证。

开始任务：

```bash
git fetch origin develop
git switch feature/a-W1shBottle
git merge origin/develop
git switch -c feat/a-任务名
```

首次创建个人 Feature 分支时使用 `git switch -c feature/a-W1shBottle origin/develop`；后续所有 Story 均复用同一个个人 Feature 分支。

完成修改：

```bash
git status
git add <修改文件>
git commit -m "feat(a): 简短说明"
git push -u origin feat/a-任务名
```

随后按分支层级创建 PR：Task 分支 → 所属 Story 分支/本人 Feature 分支，Story 分支 → 本人 Feature 分支，个人 Feature 分支 → `develop`；按 `.github/pull_request_template.md` 填写 Feature/Story/Task 与验证证据。

## 任务来源与 AI 自动化流程

1. 每位成员对应 CodeArts 中唯一一个 Feature；Feature 下建 Story，Story 下建 Task，不得跳过 Story 或 Feature 层级，不得使用他人工作项。
2. AI 开工前向对应成员请求 CodeArts 访问授权；成员仅在本机通过浏览器登录或配置个人凭据完成授权，禁止在聊天、Issue、PR、仓库或日志中传递、回显密码、验证码或 Token。
3. 获得授权后，AI 自行到 CodeArts 读取该成员自己的 Feature → Story → Task，核实层级并取得真实编号、负责人、验收条件和对应契约；不得猜测编号或操作他人工作项。
4. AI 使用读取到的 Task 编号创建或核对本人的 GitHub Issue：标题带 `TASK-xxx`，正文写明 `CodeArts Feature`、`CodeArts Story`、`CodeArts Task`，并按任务编号查重，一个 Task 只对应一个 Issue；不得替他人创建。
5. 组员把任务交给自己的 AI；AI 按 [`AGENTS.md`](AGENTS.md) 在本人 Feature 分支下创建 Task 分支（必要时建 Story 分支），先向所属 Story 分支或本人 Feature 分支提 PR，再由本人 Feature 分支向 `develop` 提 PR。
6. Task/Story 分支 PR 通过质量门禁后由作者/AI squash 合入本人 Feature 分支并删除临时分支；个人 Feature 分支向 `develop` 的 PR 须至少 1 个非作者批准且门禁通过后由作者/组长/合并 AI squash 合入；PR 链接、提交 SHA 和测试结果回写到对应 Task。
7. 里程碑由 `develop -> main` PR（使用 merge commit）合并并打 tag；测试、部署和流水线在 CodeArts 中执行。
8. CodeArts 账号、密码、Token、AK/SK 只配置在成员本机的环境变量或系统凭据管理器中，禁止提交到 GitHub；成员自行在本机授权，AI 不在聊天或仓库中收集凭据。

详情见 [`deploy/codearts/README.md`](deploy/codearts/README.md)。

### AI 自动回写 CodeArts

- 每位成员的 AI 在**每次开工前**以及日常定时检查中，先检查作者为本人、且关联本人 Feature/Story/Task 的 PR 状态。
- 发现新的已合入目标分支且满足对应层级合并条件的 PR（Task/Story 内部 PR 以质量门禁通过并已合入为准；Feature→develop / develop→main 以非作者批准且已合入为准），立即回写对应 CodeArts Task/Story/Feature；若为已批准但尚未合入，只在对应 Task 评论记录 PR 链接、commit SHA、评审结果和“待合入”，不提前标记完成；若为 `CHANGES_REQUESTED`，先处理评审意见再开始新任务。
- 满足对应层级合并条件且合入目标分支后，先核验 Feature → Story → Task 层级，再在 Task 评论补充 PR 链接、commit SHA 和测试证据，并推进到项目完成态；Story/Feature 按全部子项完成情况逐级推进。
- 自动同步必须幂等、仅使用成员本机授权、不得更新他人工作项或记录凭据；字段/层级缺失或错误时不得自动完成，先提醒负责人修正。

## AI 辅助开发规则

所有成员和 AI 工具开始前先阅读根目录 [`AGENTS.md`](AGENTS.md)。核心要求：

1. 只修改自己负责的模块目录和对应数据库目录，不改其他模块和公共文件。
2. 接口以 `contracts/openapi/module-*.yaml` 为准，事件以 `contracts/asyncapi/` 为准，公共响应/错误码/日志以 `contracts/common/` 为准，数据库以 `database/*/migration/` 冻结迁移为准。
3. SRS V4.5 与冻结设计文档禁止修改；工作区设计文档不上传到本仓库。
4. 不提交 `.env`、密码、token、云密钥、模型权重和数据集。
5. 未执行的测试不得写成通过。
6. 编码任务必须关联 `CodeArts Feature`、`CodeArts Story`、`CodeArts Task` 和 GitHub Issue，且层级严格为 Feature → Story → Task；AI 可自动执行分支、提交、推送和创建 PR，不得批准自己的 PR；Task/Story→本人 Feature 内部 PR 满足门禁后可由作者/AI 合并，Feature→develop / develop→main 须满足非作者批准和门禁后合并。
7. 每个 AI 开工前必须检查并读取组长分发的最新工作区文档中与本模块相关的需求、架构/详细设计、测试验收、质量门禁和运维设计；工作区文档不得上传到本仓库。
8. 代码 PR 必须包含单元/回归测试；按 PL01/G02 对当前 SHA 执行构建、单元测试、静态检查、契约/生成 SDK 差异和 SQL/Flyway 迁移验证，失败不得合并；PL02 烟测、PL03 夜间回归、PL04 验收按 CodeArts 后续流程执行；未执行不得标通过；覆盖率 80%/70% 当前仅为未确认建议。

## CodeArts 配合方式

- 测试、运维与 CodeArts 自动化设计由组长在组内分发，不提交到本仓库。
- 实施阶段在 CodeArts 中按 PL01–PL04 建立流水线，使用独立的 TEST / PERF / DEMO 环境和执行机，启用付费资源前需审批。
- CodeArts 侧配置与凭据放在 CodeArts 凭证管理中，不进入 Git 仓库；GitHub 与 CodeArts Repo 镜像必须核对同一提交 SHA。
- 仓库侧接入说明见 [`deploy/codearts/README.md`](deploy/codearts/README.md)。

## 项目状态

工程初始化阶段：契约、数据库迁移、骨架和协作规则已准备好；各服务业务代码、自动化测试脚本、CodeArts 流水线与云端部署尚未实施。
