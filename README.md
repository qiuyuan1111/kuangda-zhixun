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
  compose/ scripts/ codearts/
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
- `develop`：日常集成分支，所有人从它拉 feature 分支并向它提 PR。
- `feat/<模块>-<任务>` / `fix/<模块>-<任务>` / `docs/<主题>`：个人任务分支，合并后删除。
- 禁止直接 push 到 `main` 和 `develop`；所有改动通过 Pull Request 合入。

开始任务：

```bash
git checkout develop
git pull origin develop
git checkout -b feat/a-任务名
```

完成修改：

```bash
git status
git add <修改文件>
git commit -m "feat(a): 简短说明"
git push -u origin feat/a-任务名
```

随后在 GitHub 向 `develop` 创建 PR，按 `.github/pull_request_template.md` 填写验证证据。

## 任务来源与 AI 自动化流程

1. 组长在 CodeArts 的 Requirement/Task 中拆分任务，写明任务编号 `TASK-xxx`、负责人、模块、验收条件和对应契约。
2. 进入编码前，由组长或其单一同步脚本/代理创建对应 GitHub Issue；标题带 `TASK-xxx`，正文标注 `CodeArts Task: TASK-xxx`。创建前必须按任务编号查重，一个 Task 只对应一个 Issue。
3. 组员把 GitHub Issue 交给自己的 AI；AI 按 [`AGENTS.md`](AGENTS.md) 自动完成分支、编码、测试、提交、推送和创建指向 `develop` 的 PR。
4. 评审人批准后 squash 合入 `develop`；PR 链接、提交 SHA 和测试结果回写 CodeArts Task。
5. 里程碑由 `develop -> main` PR（使用 merge commit）合并并打 tag；测试、部署和流水线在 CodeArts 中执行。
6. CodeArts 账号、密码、Token、AK/SK 只配置在负责人本机的环境变量或系统凭据管理器中，禁止提交到 GitHub；未接入 CodeArts API 前，由组长把 Task 内容交给 AI 创建 Issue。

详情见 [`deploy/codearts/README.md`](deploy/codearts/README.md)。

## AI 辅助开发规则

所有成员和 AI 工具开始前先阅读根目录 [`AGENTS.md`](AGENTS.md)。核心要求：

1. 只修改自己负责的模块目录和对应数据库目录，不改其他模块和公共文件。
2. 接口以 `contracts/openapi/module-*.yaml` 为准，事件以 `contracts/asyncapi/` 为准，公共响应/错误码/日志以 `contracts/common/` 为准，数据库以 `database/*/migration/` 冻结迁移为准。
3. SRS V4.5 与冻结设计文档禁止修改；工作区设计文档不上传到本仓库。
4. 不提交 `.env`、密码、token、云密钥、模型权重和数据集。
5. 未执行的测试不得写成通过。
6. 编码任务必须关联 CodeArts Task 和 GitHub Issue；AI 可自动执行分支、提交、推送和创建 PR，但不得代替评审批准或合并自己的 PR。

## CodeArts 配合方式

- 测试、运维与 CodeArts 自动化设计由组长在组内分发，不提交到本仓库。
- 实施阶段在 CodeArts 中按 PL01–PL04 建立流水线，使用独立的 TEST / PERF / DEMO 环境和执行机，启用付费资源前需审批。
- CodeArts 侧配置与凭据放在 CodeArts 凭证管理中，不进入 Git 仓库；GitHub 与 CodeArts Repo 镜像必须核对同一提交 SHA。
- 仓库侧接入说明见 [`deploy/codearts/README.md`](deploy/codearts/README.md)。

## 项目状态

工程初始化阶段：契约、数据库迁移、骨架和协作规则已准备好；各服务业务代码、自动化测试脚本、CodeArts 流水线与云端部署尚未实施。
