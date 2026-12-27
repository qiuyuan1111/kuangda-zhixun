"""人工门禁测试。"""

from __future__ import annotations

from pathlib import Path

import pytest

from gap_agent.gatekeeper import GateError, GateKeeper, GatePolicy
from gap_agent.ledger import LedgerStore
from gap_agent.models import ApprovalDecision, GateLevel, GapItem, RubricItem


def _build_keeper(tmp_path: Path) -> tuple[GateKeeper, LedgerStore]:
    """创建带测试缺口的门禁与台账。"""
    ledger = LedgerStore(tmp_path / "ledger.sqlite3")
    ledger.save_rubric_items([RubricItem("R-001", "五", "Agent 要求")])
    ledger.save_gaps([GapItem("G-0001", "R-001", "AGENT", "Agent 缺口")])
    return GateKeeper(ledger), ledger


def test_policy_levels() -> None:
    policy = GatePolicy()
    assert policy.classify("scan_repo_state") is GateLevel.L0_AUTO
    assert policy.classify("draft_artifact") is GateLevel.L1_CONFIRM
    assert policy.classify("create_branch_and_pr") is GateLevel.L2_CONFIRM
    assert policy.classify("mark_passed") is GateLevel.L3_APPROVE
    assert policy.classify("unknown_action") is GateLevel.L2_CONFIRM


def test_require_blocks_unapproved_write(tmp_path: Path) -> None:
    keeper, ledger = _build_keeper(tmp_path)
    try:
        keeper.require("scan_repo_state", "G-0001", approved=False)
        with pytest.raises(GateError):
            keeper.require("draft_artifact", "G-0001", approved=False)
        keeper.require("draft_artifact", "G-0001", approved=True)
        with pytest.raises(GateError):
            keeper.require("mark_passed", "G-0001", approved=True)
        keeper.require("mark_passed", "G-0001", approved=True, evidence_ids=("E-0001",))
    finally:
        ledger.close()


def test_request_approval_records_and_enforces_l3_evidence(tmp_path: Path) -> None:
    keeper, ledger = _build_keeper(tmp_path)
    try:
        approval = keeper.request_approval(
            "draft_artifact",
            "G-0001",
            approved=True,
            reviewer="组长",
            comment="同意",
            evidence_ids=("E-0001",),
        )
        assert approval.decision is ApprovalDecision.APPROVED
        assert ledger.list_approvals("G-0001")[0].reviewer == "组长"
        with pytest.raises(GateError):
            keeper.request_approval("mark_passed", "G-0001", approved=True, reviewer="组长")
        with pytest.raises(GateError):
            keeper.request_approval("draft_artifact", "G-0001", approved=True, reviewer=" ")
        rejected = keeper.request_approval(
            "draft_artifact", "G-0001", approved=False, reviewer="组长"
        )
        assert rejected.decision is ApprovalDecision.REJECTED
    finally:
        ledger.close()
