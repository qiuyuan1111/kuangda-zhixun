"""编排器端到端测试（临时工作区夹具，不连接外部服务）。"""

from __future__ import annotations

from pathlib import Path
from typing import Callable

from gap_agent.models import GapStatus
from gap_agent.orchestrator import AgentConfig, AgentOrchestrator


def _prepare_repo(repo: Path) -> None:
    """创建最小仓库夹具：契约与控制器路径一致。"""
    contract = repo / "contracts" / "openapi" / "module-e.yaml"
    contract.parent.mkdir(parents=True, exist_ok=True)
    contract.write_text(
        "paths:\n  /api/v1/governance/tickets:\n    get: {}\n", encoding="utf-8"
    )
    controller = repo / "services" / "governance-service" / "src" / "main" / "java"
    controller.mkdir(parents=True, exist_ok=True)
    (controller / "TicketController.java").write_text(
        '@GetMapping(path = "/api/v1/governance/tickets")', encoding="utf-8"
    )


def _prepare_config(
    tmp_path: Path,
    docx_factory: Callable[[str, list[str]], Path],
    with_docs: bool = True,
) -> AgentConfig:
    """创建工作区、证据与配置夹具。"""
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    lines = [
        "一、目的",
        "五、Agent（智能体）要素要求",
        "Agent 须绘制状态图并说明感知—决策—行动",
        "九、详细设计阶段要求",
        "详细设计须给出 PDL 伪代码与设计模式表",
        "十一、测试阶段要求",
        "编写测试计划与测试报告",
        "十二、部署阶段要求",
        "交付部署文档与部署包或可访问的演示地址",
    ]
    rubric_path = docx_factory("workspace/rubric.docx", lines)
    if with_docs:
        (workspace / "design.md").write_text(
            "已有数据流图、数据字典、状态图、测试计划、部署文档", encoding="utf-8"
        )
    repo = tmp_path / "repo"
    _prepare_repo(repo)
    evidence = tmp_path / "evidence"
    evidence.mkdir()
    (evidence / "tn-sys-009.json").write_text(
        '{"testId": "TN-SYS-009", "passed": true}', encoding="utf-8"
    )
    return AgentConfig(
        workspace_root=workspace,
        repo_root=repo,
        evidence_root=evidence,
        rubric_path=rubric_path,
        ledger_path=tmp_path / "gap_agent" / "ledger.sqlite3",
        staging_dir=tmp_path / "gap_agent" / "staging",
        doc_limit=50,
        max_drafts=5,
    )


def test_run_once_drafts_p0_gaps_and_blocks_demo_address(
    tmp_path: Path, docx_factory: Callable[[str, list[str]], Path]
) -> None:
    config = _prepare_config(tmp_path, docx_factory)
    orchestrator = AgentOrchestrator(config)
    try:
        summary = orchestrator.run_once(limit=2)
        assert summary.rubric_count == 4
        assert summary.gap_count >= 4
        assert len(summary.drafted) == 2
        assert summary.self_check_passed == 2
        assert summary.blocked_count == 1
        gaps = orchestrator.ledger.list_gaps()
        categories = {gap.category for gap in gaps}
        assert {"AGENT", "DETAIL", "TEST", "DEPLOY"}.issubset(categories)
        blocked = [gap for gap in gaps if gap.status is GapStatus.BLOCKED]
        assert len(blocked) == 1
        assert "演示地址" in blocked[0].blocked_reason
        reviewed = [gap for gap in gaps if gap.status is GapStatus.HUMAN_REVIEW]
        assert len(reviewed) == 2
        drafts = orchestrator.ledger.list_drafts()
        assert len(drafts) == 2
        assert all(Path(draft.path).exists() for draft in drafts)
        run_logs = orchestrator.ledger._conn.execute(  # noqa: SLF001 - 校验运行日志
            "SELECT COUNT(*) AS n FROM run_log"
        ).fetchone()["n"]
        assert run_logs == 1
    finally:
        orchestrator.close()


def test_approve_moves_gap_to_approved(
    tmp_path: Path, docx_factory: Callable[[str, list[str]], Path]
) -> None:
    config = _prepare_config(tmp_path, docx_factory)
    orchestrator = AgentOrchestrator(config)
    try:
        orchestrator.run_once(limit=1)
        gaps = orchestrator.ledger.list_gaps(status=GapStatus.HUMAN_REVIEW)
        assert gaps
        approval = orchestrator.approve(
            gaps[0].gap_id, approved=True, reviewer="组长", comment="确认草稿",
            evidence_ids=("E-0001",),
        )
        assert approval.decision.value == "APPROVED"
        updated = orchestrator.ledger.get_gap(gaps[0].gap_id)
        assert updated is not None and updated.status is GapStatus.APPROVED
        board = orchestrator.board_text()
        assert "EGCA 缺口看板" in board
    finally:
        orchestrator.close()


def test_self_check_failure_degrades_without_fabrication(
    tmp_path: Path, docx_factory: Callable[[str, list[str]], Path]
) -> None:
    config = _prepare_config(tmp_path, docx_factory, with_docs=False)
    (config.evidence_root / "tn-sys-009.json").unlink()
    orchestrator = AgentOrchestrator(config)
    try:
        summary = orchestrator.run_once(limit=1)
        assert summary.drafted
        assert summary.self_check_passed == 0
        drafts = orchestrator.ledger.list_drafts()
        assert drafts
        assert "citation_check=FAIL" in drafts[0].self_check
        gap = orchestrator.ledger.get_gap(drafts[0].gap_id)
        assert gap is not None and gap.status is GapStatus.DRAFTING
    finally:
        orchestrator.close()
