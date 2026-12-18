## 本次变更

- 负责人：
- 个人 Feature 分支：`feature/<模块>-<负责人>`
- 关联 Issue：#N
- CodeArts Feature：`FEATURE-xxx`
- CodeArts Story：`STORY-xxx`
- CodeArts Task：`TASK-xxx`
- 层级确认：已在 CodeArts 确认 Task → Story → Feature 归属正确
- 模块：A / B / C / D / E / frontend / auth / gateway / common / docs
- 变更类型：功能 / 修复 / 测试 / 文档 / 公共配置
- 分支层级与目标分支：Task → Story/Feature，Story → Feature，或 Feature → develop

> 公共规则/模板/CI 变更无对应 CodeArts 工作项时，`关联 Issue`、`CodeArts Feature/Story/Task` 可填写“不适用（公共变更）”并注明快速通道依据；业务 PR 不得使用此例外。

## 改动说明

<!-- 这个 PR 做了什么，不做什么 -->

## 契约与数据库影响

- [ ] 未修改 `contracts/`
- [ ] 未修改已有 Flyway 迁移文件
- [ ] 若涉及接口/事件/表变更，已由组长确认并单独记录（说明变更记录位置）

## 验证证据

- [ ] 已运行本地构建/单元测试（写明命令和结果）
- [ ] 已对照对应 `module-*.yaml` / 事件 Schema / 迁移文件检查
- [ ] 未运行或无法运行的验证已明确说明

## 自查清单

- [ ] 只修改了本模块目录，没有改其他模块或公共文件
- [ ] PR 目标分支符合分层规则，未跨成员/跨模块使用他人 Feature 分支作为 base
- [ ] 已同步最新 `develop`，PR 未混入他人或其他模块提交
- [ ] 没有提交 `.env`、密码、token、密钥、模型权重或大文件
- [ ] 没有伪造测试结果或“通过”结论
- [ ] 前端/接口改动已附截图或请求响应样例（如适用）
