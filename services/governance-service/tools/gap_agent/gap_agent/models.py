"""EGCA（E 模块结题缺口补齐 Agent）核心数据模型。

定义缺口台账、课程要求条目、证据引用、草稿、审批与运行日志的数据类，
以及状态、优先级和门禁级别枚举。所有状态迁移集中在 ``GAP_TRANSITIONS``，
由台账层统一校验，避免调用方绕过状态机。
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime, timezone
from enum import Enum
from typing import Mapping


def utc_now_iso() -> str:
    """返回当前 UTC 时间的 ISO-8601 字符串。

    Returns:
        UTC 时间字符串，精确到秒，以 ``Z`` 结尾。
    """
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


class GapStatus(str, Enum):
    """缺口条目的生命周期状态。"""

    NEW = "NEW"
    TRIAGED = "TRIAGED"
    PLANNED = "PLANNED"
    DRAFTING = "DRAFTING"
    SELF_CHECK = "SELF_CHECK"
    HUMAN_REVIEW = "HUMAN_REVIEW"
    APPROVED = "APPROVED"
    COMMITTED = "COMMITTED"
    VERIFIED = "VERIFIED"
    CLOSED = "CLOSED"
    REJECTED = "REJECTED"
    BLOCKED = "BLOCKED"
    STALE = "STALE"


GAP_TRANSITIONS: Mapping[GapStatus, frozenset[GapStatus]] = {
    GapStatus.NEW: frozenset({GapStatus.TRIAGED, GapStatus.BLOCKED, GapStatus.STALE}),
    GapStatus.TRIAGED: frozenset(
        {GapStatus.PLANNED, GapStatus.BLOCKED, GapStatus.STALE, GapStatus.REJECTED}
    ),
    GapStatus.PLANNED: frozenset({GapStatus.DRAFTING, GapStatus.BLOCKED, GapStatus.STALE}),
    GapStatus.DRAFTING: frozenset(
        {GapStatus.SELF_CHECK, GapStatus.BLOCKED, GapStatus.STALE, GapStatus.REJECTED}
    ),
    GapStatus.SELF_CHECK: frozenset({GapStatus.HUMAN_REVIEW, GapStatus.DRAFTING, GapStatus.STALE}),
    GapStatus.HUMAN_REVIEW: frozenset(
        {GapStatus.APPROVED, GapStatus.REJECTED, GapStatus.DRAFTING, GapStatus.STALE}
    ),
    GapStatus.APPROVED: frozenset({GapStatus.COMMITTED, GapStatus.STALE}),
    GapStatus.COMMITTED: frozenset({GapStatus.VERIFIED, GapStatus.STALE}),
    GapStatus.VERIFIED: frozenset({GapStatus.CLOSED, GapStatus.STALE}),
    GapStatus.CLOSED: frozenset(),
    GapStatus.REJECTED: frozenset({GapStatus.TRIAGED, GapStatus.DRAFTING}),
    GapStatus.BLOCKED: frozenset({GapStatus.TRIAGED, GapStatus.PLANNED}),
    GapStatus.STALE: frozenset({GapStatus.TRIAGED, GapStatus.PLANNED}),
}


class Priority(str, Enum):
    """缺口优先级。"""

    P0 = "P0"
    P1 = "P1"
    P2 = "P2"


class GateLevel(str, Enum):
    """人工复核门禁级别。"""

    L0_AUTO = "L0"
    L1_CONFIRM = "L1"
    L2_CONFIRM = "L2"
    L3_APPROVE = "L3"


class EvidenceKind(str, Enum):
    """证据来源类型。"""

    DOC = "doc"
    CONTRACT = "contract"
    CODE = "code"
    TEST = "test"
    EVIDENCE = "evidence"
    DATABASE = "database"
    OTHER = "other"


class ApprovalDecision(str, Enum):
    """人工审批结论。"""

    APPROVED = "APPROVED"
    REJECTED = "REJECTED"


class TransitionError(ValueError):
    """缺口状态迁移非法时抛出的异常。"""


@dataclass(frozen=True)
class RubricItem:
    """课程结业报告要求中的一条可检查条目。

    Attributes:
        item_id: 条目编号，例如 ``R-001``。
        section: 所属章节标题。
        text: 要求原文。
        mandatory: 是否为课程硬性要求。
    """

    item_id: str
    section: str
    text: str
    mandatory: bool = True


@dataclass(frozen=True)
class EvidenceRef:
    """证据或文档的引用记录。

    Attributes:
        ref_id: 证据编号。
        path: 文件路径（相对路径或绝对路径字符串）。
        sha256: 文件内容 SHA-256。
        kind: 证据类型。
        captured_at: 采集时间（UTC ISO-8601）。
        source_run: 来源运行标识。
    """

    ref_id: str
    path: str
    sha256: str
    kind: EvidenceKind
    captured_at: str
    source_run: str = "manual"


@dataclass
class GapItem:
    """缺口台账条目。

    Attributes:
        gap_id: 缺口编号。
        rubric_ref: 关联课程要求条目编号。
        category: 缺口类别（对应 Playbook 类别）。
        title: 缺口标题。
        status: 当前状态。
        priority: 优先级。
        playbook: 对应 Playbook 标识。
        evidence_refs: 证据编号列表。
        rationale: 判定理由。
        blocked_reason: 外部阻塞原因。
        owner_action: 需要负责人或外部提供的内容。
        created_at: 创建时间。
        updated_at: 最近更新时间。
    """

    gap_id: str
    rubric_ref: str
    category: str
    title: str
    status: GapStatus = GapStatus.NEW
    priority: Priority = Priority.P2
    playbook: str = "PB-REPORT"
    evidence_refs: list[str] = field(default_factory=list)
    rationale: str = ""
    blocked_reason: str = ""
    owner_action: str = ""
    created_at: str = field(default_factory=utc_now_iso)
    updated_at: str = field(default_factory=utc_now_iso)

    def transition(self, new_status: GapStatus) -> None:
        """校验并执行状态迁移。

        Args:
            new_status: 目标状态。

        Raises:
            TransitionError: 当前状态不允许迁移到目标状态时抛出。
        """
        allowed = GAP_TRANSITIONS.get(self.status, frozenset())
        if new_status not in allowed:
            raise TransitionError(f"非法状态迁移: {self.status.value} -> {new_status.value}")
        self.status = new_status
        self.updated_at = utc_now_iso()


@dataclass
class DraftArtifact:
    """缺口对应的草稿产物。

    Attributes:
        artifact_id: 草稿编号。
        gap_id: 关联缺口编号。
        path: 暂存草稿路径。
        version: 草稿版本号。
        self_check: 自检结论摘要。
        approval_status: 审批状态（PENDING/APPROVED/REJECTED）。
        created_at: 创建时间。
    """

    artifact_id: str
    gap_id: str
    path: str
    version: int = 1
    self_check: str = ""
    approval_status: str = "PENDING"
    created_at: str = field(default_factory=utc_now_iso)


@dataclass(frozen=True)
class Approval:
    """人工门禁审批记录。

    Attributes:
        approval_id: 审批编号。
        artifact_id: 关联草稿编号（可为空字符串）。
        gap_id: 关联缺口编号。
        gate_level: 门禁级别。
        decision: 审批结论。
        reviewer: 审批人。
        comment: 审批意见。
        evidence_ids: 审批时引用的证据编号。
        created_at: 审批时间。
    """

    approval_id: str
    artifact_id: str
    gap_id: str
    gate_level: GateLevel
    decision: ApprovalDecision
    reviewer: str
    comment: str = ""
    evidence_ids: tuple[str, ...] = ()
    created_at: str = field(default_factory=utc_now_iso)


@dataclass
class RunLog:
    """一次 Agent 运行的日志记录。

    Attributes:
        run_id: 运行编号。
        trace_id: 链路追踪编号。
        started_at: 开始时间。
        finished_at: 结束时间。
        steps: 步骤记录列表。
        outcome: 运行结论。
    """

    run_id: str
    trace_id: str
    started_at: str
    finished_at: str = ""
    steps: list[dict[str, str]] = field(default_factory=list)
    outcome: str = "RUNNING"


@dataclass(frozen=True)
class DecisionLog:
    """Agent 决策记录，用于解释排序与路由依据。

    Attributes:
        decision_id: 决策编号。
        gap_id: 关联缺口编号。
        rule: 使用的规则名称。
        rationale: 决策依据说明。
        created_at: 决策时间。
    """

    decision_id: str
    gap_id: str
    rule: str
    rationale: str
    created_at: str = field(default_factory=utc_now_iso)
