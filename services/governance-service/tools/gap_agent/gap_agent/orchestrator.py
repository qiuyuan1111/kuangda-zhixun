"""EGCA 感知—决策—行动编排器。

主循环：``sense``（解析课程要求并扫描工作区/仓库/证据）→ ``decide``
（覆盖矩阵、缺口台账、优先级与依赖排序）→ ``draft_gap``（Playbook 渲染、
暂存草稿、自检、状态机推进）→ 报告（运行日志）。默认不执行任何外部写入。
"""

from __future__ import annotations

import logging
import uuid
from dataclasses import dataclass, field
from pathlib import Path

from gap_agent.coverage import build_coverage, topological_order
from gap_agent.gatekeeper import GateKeeper
from gap_agent.ledger import LedgerStore
from gap_agent.model_adapter import SafeModelAdapter, build_adapter_from_env
from gap_agent.models import (
    Approval,
    ApprovalDecision,
    DecisionLog,
    DraftArtifact,
    GapItem,
    GapStatus,
    Priority,
    RubricItem,
    RunLog,
    utc_now_iso,
)
from gap_agent.playbooks import PlaybookRegistry
from gap_agent.rubric import parse_rubric_docx
from gap_agent.scanner import ScanSnapshot, build_snapshot
from gap_agent.selfcheck import CheckResult, SelfChecker, check_contract_consistency
from gap_agent.tools import ToolRegistry

LOGGER = logging.getLogger(__name__)


@dataclass(frozen=True)
class AgentConfig:
    """EGCA 运行配置。

    Attributes:
        workspace_root: 工作区文档根目录。
        repo_root: 代码仓库根目录。
        evidence_root: 证据根目录。
        rubric_path: 课程要求 docx 路径。
        ledger_path: SQLite 台账路径。
        staging_dir: 暂存草稿目录。
        doc_limit: 文档扫描上限。
        max_drafts: 单次运行最多起草缺口数。
    """

    workspace_root: Path
    repo_root: Path
    evidence_root: Path
    rubric_path: Path
    ledger_path: Path
    staging_dir: Path
    doc_limit: int = 200
    max_drafts: int = 5


@dataclass
class RunSummary:
    """一次运行的结果摘要。

    Attributes:
        run_id: 运行编号。
        trace_id: 链路追踪编号。
        rubric_count: 课程要求条目数。
        evidence_count: 证据引用数。
        gap_count: 缺口数。
        drafted: 已起草缺口编号列表。
        self_check_passed: 自检通过数。
        blocked_count: 阻塞缺口数。
        status_counts: 各状态缺口数量。
    """

    run_id: str
    trace_id: str
    rubric_count: int = 0
    evidence_count: int = 0
    gap_count: int = 0
    drafted: list[str] = field(default_factory=list)
    self_check_passed: int = 0
    blocked_count: int = 0
    status_counts: dict[str, int] = field(default_factory=dict)


class AgentOrchestrator:
    """EGCA 主循环编排器。

    Args:
        config: 运行配置。
        ledger: 可选台账实例（测试注入）；为空时按配置创建。
        model_adapter: 可选模型适配器；为空时按环境变量构造。
    """

    def __init__(
        self,
        config: AgentConfig,
        ledger: LedgerStore | None = None,
        model_adapter: SafeModelAdapter | None = None,
    ) -> None:
        self._config = config
        self._owns_ledger = ledger is None
        self._ledger = ledger or LedgerStore(config.ledger_path)
        self._gatekeeper = GateKeeper(self._ledger)
        self._registry = PlaybookRegistry()
        self._checker = SelfChecker()
        self._tools = ToolRegistry(self._ledger, self._gatekeeper, config.staging_dir)
        self._model = model_adapter or build_adapter_from_env()
        self._snapshot: ScanSnapshot | None = None
        self._rubric_items: list[RubricItem] = []

    @property
    def ledger(self) -> LedgerStore:
        """返回台账实例。"""
        return self._ledger

    @property
    def tools(self) -> ToolRegistry:
        """返回工具注册表。"""
        return self._tools

    def close(self) -> None:
        """释放由编排器持有的台账连接。"""
        if self._owns_ledger:
            self._ledger.close()

    def sense(self) -> tuple[ScanSnapshot, list[RubricItem]]:
        """感知阶段：解析课程要求并扫描工作区、仓库与证据。

        Returns:
            ``(snapshot, rubric_items)``。
        """
        items = parse_rubric_docx(self._config.rubric_path)
        snapshot = build_snapshot(
            self._config.workspace_root,
            self._config.repo_root,
            self._config.evidence_root,
            self._config.doc_limit,
        )
        rubric_name = self._config.rubric_path.name
        snapshot.doc_texts = {
            key: value
            for key, value in snapshot.doc_texts.items()
            if Path(key).name != rubric_name
        }
        snapshot.workspace_refs = [
            ref for ref in snapshot.workspace_refs if Path(ref.path).name != rubric_name
        ]
        self._ledger.save_rubric_items(items)
        self._ledger.save_evidence(snapshot.all_refs())
        self._snapshot = snapshot
        self._rubric_items = items
        return snapshot, items

    def decide(
        self,
        snapshot: ScanSnapshot,
        items: list[RubricItem],
    ) -> list[GapItem]:
        """决策阶段：构建覆盖矩阵、缺口台账与优先级排序。

        Args:
            snapshot: 感知快照。
            items: 课程要求条目。

        Returns:
            排序后的缺口列表。
        """
        report = build_coverage(items, snapshot)
        refs = snapshot.all_refs()
        preferred = [*snapshot.evidence_refs, *snapshot.workspace_refs]
        default_refs = [ref.ref_id for ref in preferred[:3]]
        for gap in report.gaps:
            if not gap.evidence_refs:
                gap.evidence_refs = list(default_refs)
        ordered = topological_order(report.gaps)
        self._ledger.save_gaps(ordered)
        for gap in ordered:
            self._ledger.add_decision(
                DecisionLog(
                    decision_id=f"DC-{gap.gap_id}",
                    gap_id=gap.gap_id,
                    rule="coverage_priority_dag",
                    rationale=(
                        f"status={gap.status.value}; priority={gap.priority.value}; "
                        f"playbook={gap.playbook}; {gap.rationale}"
                    ),
                )
            )
        LOGGER.info(
            "决策完成: gaps=%d p0=%d blocked=%d",
            len(ordered),
            sum(1 for gap in ordered if gap.priority is Priority.P0),
            sum(1 for gap in ordered if gap.status is GapStatus.BLOCKED),
        )
        return ordered

    def draft_gap(self, gap: GapItem) -> DraftArtifact | None:
        """为单个缺口渲染草稿、执行自检并推进状态。

        Args:
            gap: 缺口条目。

        Returns:
            草稿产物；缺口处于阻塞或终态时返回 ``None``。
        """
        if gap.status in (GapStatus.BLOCKED, GapStatus.CLOSED, GapStatus.REJECTED):
            return None
        if self._snapshot is None:
            raise RuntimeError("请先执行 sense/decide 再起草")
        playbook = self._registry.get(gap.playbook)
        refs_by_id = {ref.ref_id: ref for ref in self._snapshot.all_refs()}
        evidence_refs = [refs_by_id[ref_id] for ref_id in gap.evidence_refs
                         if ref_id in refs_by_id]
        requirement = next(
            (item.text for item in self._rubric_items if item.item_id == gap.rubric_ref),
            "",
        )
        draft_text = playbook.render(
            gap, evidence_refs, context={"requirement": requirement}
        )
        if self._model.has_primary:
            response = self._model.generate(
                f"请润色以下 EGCA 草稿，不得新增未引用结论:\n{draft_text}"
            )
            if not response.degraded and response.text.strip():
                draft_text = response.text
        self._config.staging_dir.mkdir(parents=True, exist_ok=True)
        draft_path = self._config.staging_dir / f"{gap.gap_id}.md"
        draft_path.write_text(draft_text, encoding="utf-8")
        self._advance_to(gap, GapStatus.DRAFTING)
        self._advance_to(gap, GapStatus.SELF_CHECK)
        known_ids = [ref.ref_id for ref in self._snapshot.all_refs()]
        contract_result = self._contract_check()
        report = self._checker.check(
            draft_text, playbook.spec.sections, known_ids, contract_result
        )
        target = GapStatus.HUMAN_REVIEW if report.passed else GapStatus.DRAFTING
        self._advance_to(gap, target)
        artifact = DraftArtifact(
            artifact_id=f"DR-{gap.gap_id}",
            gap_id=gap.gap_id,
            path=str(draft_path),
            version=1,
            self_check=report.summary(),
            approval_status="PENDING",
        )
        self._ledger.add_draft(artifact)
        self._ledger.add_decision(
            DecisionLog(
                decision_id=f"DC-DRAFT-{gap.gap_id}",
                gap_id=gap.gap_id,
                rule="playbook_selfcheck",
                rationale=(
                    f"playbook={gap.playbook}; self_check={'PASS' if report.passed else 'FAIL'}; "
                    f"failed={','.join(report.failed_names())}"
                ),
            )
        )
        return artifact

    def _contract_check(self) -> CheckResult | None:
        """在配置包含契约与控制器目录时执行契约一致性检查。"""
        contract = self._config.repo_root / "contracts" / "openapi" / "module-e.yaml"
        controllers = (
            self._config.repo_root
            / "services"
            / "governance-service"
            / "src"
            / "main"
            / "java"
        )
        if not contract.exists() or not controllers.exists():
            return None
        return check_contract_consistency(contract, controllers)

    def _advance_to(self, gap: GapItem, target: GapStatus) -> None:
        """按状态机路径推进缺口状态并持久化。"""
        paths: dict[GapStatus, tuple[GapStatus, ...]] = {
            GapStatus.TRIAGED: (GapStatus.TRIAGED,),
            GapStatus.PLANNED: (GapStatus.TRIAGED, GapStatus.PLANNED),
            GapStatus.DRAFTING: (
                GapStatus.TRIAGED,
                GapStatus.PLANNED,
                GapStatus.DRAFTING,
            ),
            GapStatus.SELF_CHECK: (
                GapStatus.TRIAGED,
                GapStatus.PLANNED,
                GapStatus.DRAFTING,
                GapStatus.SELF_CHECK,
            ),
            GapStatus.HUMAN_REVIEW: (
                GapStatus.TRIAGED,
                GapStatus.PLANNED,
                GapStatus.DRAFTING,
                GapStatus.SELF_CHECK,
                GapStatus.HUMAN_REVIEW,
            ),
        }
        if target is GapStatus.DRAFTING and gap.status is GapStatus.SELF_CHECK:
            self._ledger.update_gap_status(gap.gap_id, GapStatus.DRAFTING)
            gap.status = GapStatus.DRAFTING
            return
        path = paths.get(target, (target,))
        start = path.index(gap.status) + 1 if gap.status in path else 0
        for step in path[start:]:
            self._ledger.update_gap_status(gap.gap_id, step)
            gap.status = step
            gap.updated_at = utc_now_iso()

    def run_once(self, limit: int | None = None) -> RunSummary:
        """执行一次完整主循环。

        Args:
            limit: 本次最多起草的缺口数；默认使用配置值。

        Returns:
            :class:`RunSummary`。
        """
        max_drafts = limit if limit is not None else self._config.max_drafts
        run_id = f"RUN-{uuid.uuid4().hex[:10]}"
        trace_id = uuid.uuid4().hex
        run = RunLog(run_id=run_id, trace_id=trace_id, started_at=utc_now_iso())
        snapshot, items = self.sense()
        run.steps.append({"step": "sense", "detail": f"rubric={len(items)}"})
        gaps = self.decide(snapshot, items)
        run.steps.append({"step": "decide", "detail": f"gaps={len(gaps)}"})
        summary = RunSummary(
            run_id=run_id,
            trace_id=trace_id,
            rubric_count=len(items),
            evidence_count=len(snapshot.all_refs()),
            gap_count=len(gaps),
            blocked_count=sum(1 for gap in gaps if gap.status is GapStatus.BLOCKED),
        )
        drafted_count = 0
        for gap in gaps:
            if drafted_count >= max_drafts:
                break
            if gap.status is GapStatus.BLOCKED:
                continue
            if gap.status not in (GapStatus.NEW, GapStatus.TRIAGED, GapStatus.PLANNED):
                continue
            artifact = self.draft_gap(gap)
            if artifact is None:
                continue
            drafted_count += 1
            summary.drafted.append(gap.gap_id)
            if gap.status is GapStatus.HUMAN_REVIEW:
                summary.self_check_passed += 1
            run.steps.append(
                {"step": "draft", "detail": f"{gap.gap_id} status={gap.status.value}"}
            )
        final_gaps = self._ledger.list_gaps()
        counts: dict[str, int] = {}
        for gap in final_gaps:
            counts[gap.status.value] = counts.get(gap.status.value, 0) + 1
        summary.status_counts = counts
        run.finished_at = utc_now_iso()
        run.outcome = "COMPLETED"
        run.steps.append({"step": "report", "detail": f"drafted={drafted_count}"})
        self._ledger.add_run_log(run)
        LOGGER.info(
            "运行完成 run=%s drafted=%d passed=%d", run_id, drafted_count,
            summary.self_check_passed
        )
        return summary

    def approve(
        self,
        gap_id: str,
        approved: bool,
        reviewer: str,
        comment: str = "",
        evidence_ids: tuple[str, ...] = (),
    ) -> Approval:
        """登记人工确认并推进缺口状态。

        Args:
            gap_id: 缺口编号。
            approved: 是否批准。
            reviewer: 审批人。
            comment: 审批意见。
            evidence_ids: 证据编号。

        Returns:
            :class:`Approval`。
        """
        gap = self._ledger.get_gap(gap_id)
        if gap is None:
            raise KeyError(f"缺口不存在: {gap_id}")
        approval = self._gatekeeper.request_approval(
            "draft_artifact",
            gap_id,
            approved=approved,
            reviewer=reviewer,
            comment=comment,
            evidence_ids=evidence_ids,
        )
        if gap.status is GapStatus.HUMAN_REVIEW:
            target = GapStatus.APPROVED if approved else GapStatus.REJECTED
            self._ledger.update_gap_status(gap_id, target)
            gap.status = target
        elif approved and gap.status is GapStatus.REJECTED:
            self._ledger.update_gap_status(gap_id, GapStatus.DRAFTING)
            gap.status = GapStatus.DRAFTING
        return approval

    def board_text(self) -> str:
        """生成缺口看板文本。"""
        gaps = self._ledger.list_gaps()
        lines = ["EGCA 缺口看板", "=" * 40]
        for priority in (Priority.P0, Priority.P1, Priority.P2):
            group = [gap for gap in gaps if gap.priority is priority]
            lines.append(f"[{priority.value}] {len(group)} 项")
            for gap in group:
                suffix = f" 阻塞: {gap.blocked_reason}" if gap.blocked_reason else ""
                lines.append(
                    f"  - {gap.gap_id} [{gap.status.value}] {gap.title} "
                    f"(playbook={gap.playbook}){suffix}"
                )
        return "\n".join(lines)
