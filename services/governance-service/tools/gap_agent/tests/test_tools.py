"""工具注册表与门禁调用测试。"""

from __future__ import annotations

from pathlib import Path

from gap_agent.gatekeeper import GateKeeper
from gap_agent.ledger import LedgerStore
from gap_agent.models import GapItem, Priority, RubricItem
from gap_agent.tools import ToolRegistry


def _build_registry(tmp_path: Path) -> tuple[ToolRegistry, LedgerStore]:
    """创建测试工具注册表。"""
    ledger = LedgerStore(tmp_path / "ledger.sqlite3")
    ledger.save_rubric_items([RubricItem("R-001", "五", "Agent 要求")])
    ledger.save_gaps([GapItem("G-0001", "R-001", "AGENT", "Agent 缺口", priority=Priority.P0)])
    registry = ToolRegistry(ledger, GateKeeper(ledger), tmp_path / "staging")
    return registry, ledger


def test_read_only_tool_runs_without_approval(tmp_path: Path) -> None:
    registry, ledger = _build_registry(tmp_path)
    try:
        repo = tmp_path / "repo"
        repo.mkdir()
        result = registry.call("scan_repo_state", repo_root=str(repo))
        assert result.ok
        assert "branch" in result.data
        result2 = registry.call("query_ledger", priority="P0")
        assert result2.ok
        assert result2.data["count"] == 1
    finally:
        ledger.close()


def test_write_tool_requires_approval_and_writes_staging(tmp_path: Path) -> None:
    registry, ledger = _build_registry(tmp_path)
    try:
        denied = registry.call("draft_artifact", gap_id="G-0001", content="草稿")
        assert not denied.ok
        assert "人工确认" in denied.error
        allowed = registry.call(
            "draft_artifact", gap_id="G-0001", content="草稿内容", approved=True
        )
        assert allowed.ok
        path = Path(allowed.data["path"])
        assert path.exists()
        assert path.read_text(encoding="utf-8") == "草稿内容"
        malicious = registry.call(
            "draft_artifact", gap_id="../evil", content="x", approved=True
        )
        assert not malicious.ok
        assert "非法缺口编号" in malicious.error
    finally:
        ledger.close()


def test_dry_run_pr_and_workitem_plans(tmp_path: Path) -> None:
    registry, ledger = _build_registry(tmp_path)
    try:
        pr = registry.call(
            "create_branch_and_pr",
            branch="feat/e-demo",
            title="demo",
            body="body",
            approved=True,
        )
        assert pr.ok
        assert pr.data["dry_run"] is True
        wb = registry.call(
            "writeback_workitems",
            workitem_id="71407812",
            comment="evidence",
            approved=True,
        )
        assert wb.ok
        assert wb.data["dry_run"] is True
    finally:
        ledger.close()


def test_parse_rubric_code_facts_and_local_checks(
    tmp_path: Path, docx_factory
) -> None:
    registry, ledger = _build_registry(tmp_path)
    try:
        rubric = docx_factory("rubric.docx", ["五、Agent（智能体）要素要求", "Agent 须绘制状态图"])
        parsed = registry.call("parse_rubric", rubric_path=str(rubric))
        assert parsed.ok and parsed.data["count"] == 1
        repo = tmp_path / "repo"
        java = repo / "services" / "governance-service" / "src" / "main" / "java"
        java.mkdir(parents=True)
        (java / "DemoController.java").write_text(
            '@GetMapping(path = "/api/v1/demo")\npublic class DemoController {}',
            encoding="utf-8",
        )
        migration = repo / "database" / "governance" / "migration"
        migration.mkdir(parents=True)
        (migration / "V1__demo.sql").write_text("SELECT 1;", encoding="utf-8")
        facts = registry.call("extract_code_facts", repo_root=str(repo))
        assert facts.ok
        assert "DemoController" in facts.data["classes"]
        assert facts.data["endpoint_count"] == 1
        assert facts.data["migrations"] == ["V1__demo.sql"]
        compile_dir = tmp_path / "compile_demo"
        compile_dir.mkdir()
        (compile_dir / "demo.py").write_text("value = 1\n", encoding="utf-8")
        checked = registry.call("run_local_checks", kind="py_compile", target=str(compile_dir))
        assert checked.ok and checked.data["ok"] and checked.data["files"] == 1
        invalid = registry.call("run_local_checks", kind="unknown")
        assert not invalid.ok
    finally:
        ledger.close()


def test_unknown_tool_and_validation_tools(tmp_path: Path) -> None:
    registry, ledger = _build_registry(tmp_path)
    try:
        unknown = registry.call("no_such_tool")
        assert not unknown.ok
        draft = "## 要求与现状\n- 内容 [E:E-0001]\n"
        lint = registry.call("rubric_lint", draft_text=draft, sections=["要求与现状"])
        assert lint.ok and lint.data["passed"]
        fab = registry.call("no_fabrication_check", draft_text="- 已通过")
        assert fab.ok and not fab.data["passed"]
    finally:
        ledger.close()
