---
name: 开发任务
about: 拆分模块开发、接口实现、测试或文档任务
title: "[模块] "
labels: ""
assignees: ""
---

## 任务来源

- 开工前规则同步：已执行 `git fetch origin develop`，查看上次同步点以来所有成员的变更，将最新 `origin/develop` 合入本人 Feature 分支，并阅读最新 `AGENTS.md`、`README.md`、`.github` 模板和相关契约/迁移
- 开工前 PR 状态检查：已检查本人 PR 的 `APPROVED`/已合入/`CHANGES_REQUESTED` 状态，并完成对应 CodeArts Task 回写或“待合入”记录
- 负责人：
- 个人 Feature 分支：`feature/<模块>-<负责人>`
- CodeArts Feature：`FEATURE-xxx`
- CodeArts Story：`STORY-xxx`
- CodeArts Task：`TASK-xxx`
- CodeArts 链接：
- 层级确认：已在 CodeArts 确认 Task 属于该 Story，Story 属于该 Feature
- 去重确认：已按 `CodeArts Task: TASK-xxx` 搜索，确认没有重复 Issue

## 目标

<!-- 完成后可验收的结果 -->

## 范围

- 模块：
- 目录：
- 对应契约：
- 对应数据库迁移：
- 禁止修改：`contracts/`、`libs/`、`gateway/`、`auth/`、`deploy/`、`.github/`、其他模块目录及已有迁移文件

## 验收条件

- [ ]
- [ ] 本地验证命令与结果已记录

## 验证命令

- 待填写

## 依赖 / 风险

<!-- 需要其他模块或组长确认的事项 -->
