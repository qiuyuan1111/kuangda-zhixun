"""缺口台账 SQLite 持久化测试。"""

from __future__ import annotations

import sqlite3
from pathlib import Path

import pytest

from gap_agent.ledger import LedgerStore
from gap_agent.models import (
    Approval,
    ApprovalDecision,
    DecisionLog,
    DraftArtifact,
    EvidenceKind,
    EvidenceRef,
    GapItem,
    GapStatus,
    GateLevel,
    Priority,
    RubricItem,
    RunLog,
    TransitionError,
)


def _build_store(tmp_path: Path) -> LedgerStore:
    """创建测试台账并写入基础数据。"""
    store = LedgerStore(tmp_path / "ledger.sqlite3")
    store.save_rubric_items([RubricItem("R-001", "五", "Agent 要求")])
    store.save_evidence(
        [
            EvidenceRef(
                "E-0001", "evidence.json", "abc", EvidenceKind.EVIDENCE, "2026-12-27T00:00:00Z"
            )
        ]
    )
    store.save_gaps(
        [
            GapItem(
                "G-0001",
                "R-001",
                "AGENT",
                "Agent 缺口",
                priority=Priority.P0,
                playbook="PB-AGENT",
                evidence_refs=["E-0001"],
            )
        ]
    )
    return store


def test_schema_contains_required_tables(tmp_path: Path) -> None:
    store = _build_store(tmp_path)
    try:
        rows = store._conn.execute(  # noqa: SLF001 - 测试校验表结构
            "SELECT name FROM sqlite_master WHERE type = 'table'"
        ).fetchall()
        names = {row["name"] for row in rows}
        expected = {
            "rubric_item",
            "evidence_ref",
            "gap_item",
            "gap_evidence",
            "draft_artifact",
            "approval",
            "run_log",
            "tool_call",
            "decision_log",
        }
        assert expected.issubset(names)
        assert store.list_gaps()[0].evidence_refs == ["E-0001"]
    finally:
        store.close()


def test_transition_and_invalid_transition(tmp_path: Path) -> None:
    store = _build_store(tmp_path)
    try:
        gap = store.update_gap_status("G-0001", GapStatus.TRIAGED)
        assert gap.status is GapStatus.TRIAGED
        with pytest.raises(TransitionError):
            store.update_gap_status("G-0001", GapStatus.CLOSED)
        with pytest.raises(KeyError):
            store.update_gap_status("G-9999", GapStatus.TRIAGED)
    finally:
        store.close()


def test_drafts_approvals_runs_and_decisions_persist(tmp_path: Path) -> None:
    store = _build_store(tmp_path)
    try:
        store.add_draft(DraftArtifact("DR-1", "G-0001", "staging/G-0001.md", self_check="ok"))
        store.add_approval(
            Approval(
                "AP-1",
                "DR-1",
                "G-0001",
                GateLevel.L1_CONFIRM,
                ApprovalDecision.APPROVED,
                "组长",
                "ok",
                ("E-0001",),
            )
        )
        store.add_run_log(RunLog("RUN-1", "trace-1", "2026-12-27T00:00:00Z", steps=[{"a": "b"}]))
        store.add_tool_call("scan_repo_state", GateLevel.L0_AUTO, True, True, "ok", "RUN-1")
        store.add_decision(DecisionLog("DC-1", "G-0001", "rule", "rationale"))
        assert store.list_drafts("G-0001")[0].artifact_id == "DR-1"
        assert store.list_approvals("G-0001")[0].decision is ApprovalDecision.APPROVED
        run = store.get_run_log("RUN-1")
        assert run is not None and run.steps == [{"a": "b"}]
        assert store.list_decisions("G-0001")[0].rule == "rule"
        calls = store._conn.execute(  # noqa: SLF001 - 测试校验工具调用记录
            "SELECT COUNT(*) AS n FROM tool_call"
        ).fetchone()["n"]
        assert calls == 1
    finally:
        store.close()


def test_foreign_key_enforced(tmp_path: Path) -> None:
    store = LedgerStore(tmp_path / "ledger.sqlite3")
    try:
        with pytest.raises(sqlite3.IntegrityError):
            store.save_gaps([GapItem("G-X", "R-404", "AGENT", "无关联要求")])
    finally:
        store.close()
