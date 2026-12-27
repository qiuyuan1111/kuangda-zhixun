# EGCA（E 模块结题缺口补齐 Agent）

EGCA 是 E 模块结题验收的开发辅助元 Agent：对照《软件工程》课程结业报告要求、
工作区文档/设计包、仓库代码/契约与执行证据，生成缺口台账、补齐计划与草稿，
并在人工门禁下写入交付材料。它不替代业务服务 Agent，默认不执行任何外部写入。

## 架构

- `models.py`：缺口/要求/证据/草稿/审批/运行日志数据类与状态机。
- `rubric.py`：解析课程要求 docx 为可检查条目。
- `scanner.py`：扫描工作区文档、仓库事实与证据目录（SHA-256）。
- `coverage.py`：覆盖矩阵、缺口识别、P0/P1/P2 优先级与 Playbook 依赖排序。
- `ledger.py`：SQLite 台账（9 张表，满足 3NF，状态迁移受校验）。
- `playbooks.py`：9 个 Playbook（AGENT/SA-OOA/ARCH/DETAIL/TEST/DEPLOY/CONSIST/CODE/REPORT）。
- `selfcheck.py`：章节、引用、防造假与契约一致性自检。
- `gatekeeper.py`：L0 自动 / L1 确认 / L2 确认 / L3 明确批准门禁。
- `model_adapter.py`：可选 LLM 适配器（30s 超时、重试 1 次、熔断、模板降级）。
- `tools.py`：工具注册表（只读/校验/受控写入，写入默认暂存或 dry-run；含 parse_rubric、inventory_docs、scan_repo_state、extract_code_facts、read_evidence、diff_consistency、run_local_checks、query_ledger 及校验/写入工具）。
- `orchestrator.py`：感知→决策→行动→自检→报告主循环。
- `cli.py`：命令行入口。
- `tests/golden_set.json`：黄金集（9 类课程要求、27 条缺口），由 `test_golden_set.py` 回放校验。

## 快速开始

运行期无第三方依赖；测试需要开发依赖 `pytest`（`pip install pytest`），
`pyproject.toml` 的 `dependencies` 保持为空。

```bash
cd services/governance-service/tools/gap_agent

# 运行测试（pytest）
python -m pytest tests -q

# 扫描并生成缺口台账（默认仓库根=当前目录，工作区=../code，证据=../.qoder_state）
python -m gap_agent --repo ../../../.. scan

# 查看台账 / 看板 / 补齐计划
python -m gap_agent --repo ../../../.. ledger
python -m gap_agent --repo ../../../.. board
python -m gap_agent --repo ../../../.. plan

# 起草并自检（草稿写入 ../.qoder_state/gap_agent/staging/）
python -m gap_agent --repo ../../../.. draft --limit 3

# 人工确认 / 否决
python -m gap_agent --repo ../../../.. approve --gap G-0001 --decision approve \
  --reviewer 组长 --evidence E-0001

# 契约与控制器一致性检查、工具目录
python -m gap_agent --repo ../../../.. check
python -m gap_agent --repo ../../../.. tools
```

## 配置

复制 `.env.example` 为本地忽略文件或导出环境变量。`GAP_AGENT_LLM_BASE_URL` 与
`GAP_AGENT_LLM_API_KEY` 同时配置时启用 OpenAI 兼容 LLM；否则使用确定性模板
降级模式（草稿带 `TODO_HUMAN` 标记）。密钥不得提交仓库或写入日志。

## 门禁与安全

- L0 自动：扫描、比对、台账、校验、暂存草稿。
- L1 确认：写入工作区交付文档（展示 diff、备份原文件）。
- L2 确认：建分支/PR、回写本人 CodeArts（当前实现为 dry-run 计划）。
- L3 明确批准：标记测试通过、合并 PR、使用云资源，必须附证据编号。
- 硬规则：不伪造测试结果；无证据不得写“通过/达标”；不改冻结基线而不留变更记录；
  不输出密钥；不删除历史证据；不自动批准自己的草稿。

## 验证

- `python -m pytest tests -q`：45 项用例通过（单元/集成/黄金集回放/降级/门禁）。
- `python -m pytest tests -q --cov=gap_agent --cov-report=term-missing`：语句覆盖率约 91%
  （最近一次：45 passed，TOTAL 91%）。
- 代码遵循《编程规范说明》V1.0（Google Python Style Guide）：4 空格缩进、
  UTF-8/LF、行宽 ≤100、Google 风格 docstring、完整类型标注、窄异常、logging。
