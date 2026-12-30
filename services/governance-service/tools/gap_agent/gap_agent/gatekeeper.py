"""EGCA 人工复核门禁（L0-L3）。

L0 自动执行（只读扫描/校验/台账）；L1 需确认写入工作区交付文档；
L2 需确认建分支/PR/回写本人 CodeArts；L3 需明确批准标记测试通过、
合并 PR 或使用云资源，且必须附证据编号。所有审批记录写入台账。
"""

from __future__ import annotations

import logging
import uuid
from dataclasses import dataclass

from gap_agent.ledger import LedgerStore
from gap_agent.models import Approval, ApprovalDecision, GateLevel

LOGGER = logging.getLogger(__name__)


class GateError(PermissionError):
    """门禁校验失败时抛出的异常。"""


_AUTO_ACTIONS = frozenset(
    {
        "parse_rubric",
        "inventory_docs",
        "scan_repo_state",
        "extract_code_facts",
        "read_evidence",
        "diff_consistency",
        "run_local_checks",
        "query_ledger",
        "rubric_lint",
        "citation_check",
        "contract_lint",
        "no_fabrication_check",
        "scan",
        "ledger",
        "plan",
        "check",
        "board",
    }
)
_L1_ACTIONS = frozenset(
    {"draft_artifact", "render_diagram", "update_trace_matrix", "write_workspace"}
)
_L2_ACTIONS = frozenset({"create_branch_and_pr", "writeback_workitems"})
_L3_ACTIONS = frozenset({"mark_passed", "merge_pr", "use_cloud_resource"})


@dataclass(frozen=True)
class GatePolicy:
    """门禁级别判定策略。"""

    def classify(self, action: str) -> GateLevel:
        """按动作名称判定门禁级别。

        Args:
            action: 动作或工具名称。

        Returns:
            :class:`GateLevel`。
        """
        if action in _AUTO_ACTIONS:
            return GateLevel.L0_AUTO
        if action in _L1_ACTIONS:
            return GateLevel.L1_CONFIRM
        if action in _L2_ACTIONS:
            return GateLevel.L2_CONFIRM
        if action in _L3_ACTIONS:
            return GateLevel.L3_APPROVE
        return GateLevel.L2_CONFIRM


class GateKeeper:
    """人工门禁执行器。

    Args:
        ledger: 台账存储，用于保存审批记录。
        policy: 门禁策略。
    """

    def __init__(self, ledger: LedgerStore, policy: GatePolicy | None = None) -> None:
        self._ledger = ledger
        self._policy = policy or GatePolicy()

    def classify(self, action: str) -> GateLevel:
        """返回动作对应的门禁级别。"""
        return self._policy.classify(action)

    def is_auto(self, action: str) -> bool:
        """判断动作是否可自动执行。"""
        return self.classify(action) is GateLevel.L0_AUTO

    def request_approval(
        self,
        action: str,
        gap_id: str,
        *,
        approved: bool | None,
        reviewer: str,
        artifact_id: str = "",
        comment: str = "",
        evidence_ids: tuple[str, ...] = (),
    ) -> Approval:
        """登记人工审批结论。

        Args:
            action: 被门禁的动作名称。
            gap_id: 关联缺口编号。
            approved: 人工结论；``None`` 表示未确认（按拒绝记录）。
            reviewer: 审批人。
            artifact_id: 关联草稿编号。
            comment: 审批意见。
            evidence_ids: 证据编号列表。

        Returns:
            :class:`Approval`。

        Raises:
            GateError: 审批人为空或 L3 缺少证据编号时抛出。
        """
        level = self.classify(action)
        if not reviewer.strip():
            raise GateError("审批人不能为空")
        decision = ApprovalDecision.APPROVED if approved else ApprovalDecision.REJECTED
        if level is GateLevel.L3_APPROVE and decision is ApprovalDecision.APPROVED:
            if not evidence_ids:
                raise GateError("L3 批准必须附证据编号")
        approval = Approval(
            approval_id=f"AP-{uuid.uuid4().hex[:10]}",
            artifact_id=artifact_id,
            gap_id=gap_id,
            gate_level=level,
            decision=decision,
            reviewer=reviewer.strip(),
            comment=comment,
            evidence_ids=tuple(evidence_ids),
        )
        self._ledger.add_approval(approval)
        LOGGER.info(
            "门禁审批 action=%s level=%s decision=%s gap=%s reviewer=%s",
            action,
            level.value,
            decision.value,
            gap_id,
            approval.reviewer,
        )
        return approval

    def require(
        self,
        action: str,
        gap_id: str,
        *,
        approved: bool,
        evidence_ids: tuple[str, ...] = (),
    ) -> None:
        """校验动作是否被允许执行。

        Args:
            action: 动作名称。
            gap_id: 关联缺口编号。
            approved: 是否已获人工确认。
            evidence_ids: 证据编号列表（L3 必填）。

        Raises:
            GateError: 未获确认或 L3 缺少证据编号时抛出。
        """
        level = self.classify(action)
        if level is GateLevel.L0_AUTO:
            return
        if not approved:
            raise GateError(f"动作 {action} 需要 {level.value} 人工确认（gap={gap_id}）")
        if level is GateLevel.L3_APPROVE and not evidence_ids:
            raise GateError(f"动作 {action} 为 L3 批准，必须附证据编号（gap={gap_id}）")
