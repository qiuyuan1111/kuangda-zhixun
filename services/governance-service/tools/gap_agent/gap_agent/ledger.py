"""EGCA 缺口台账持久化（SQLite，满足 3NF）。

表结构：``rubric_item``、``evidence_ref``、``gap_item``、``gap_evidence``、
``draft_artifact``、``approval``、``run_log``、``tool_call``、``decision_log``。
所有缺口状态变更必须经过 :meth:`GapItem.transition` 校验后写回。
"""

from __future__ import annotations

import json
import logging
import sqlite3
from pathlib import Path

from gap_agent.models import (
    Approval,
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
    utc_now_iso,
)

LOGGER = logging.getLogger(__name__)

_SCHEMA = """
CREATE TABLE IF NOT EXISTS rubric_item (
    item_id TEXT PRIMARY KEY,
    section TEXT NOT NULL,
    text TEXT NOT NULL,
    mandatory INTEGER NOT NULL DEFAULT 1
);
CREATE TABLE IF NOT EXISTS evidence_ref (
    ref_id TEXT PRIMARY KEY,
    path TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    kind TEXT NOT NULL,
    captured_at TEXT NOT NULL,
    source_run TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS gap_item (
    gap_id TEXT PRIMARY KEY,
    rubric_ref TEXT NOT NULL,
    category TEXT NOT NULL,
    title TEXT NOT NULL,
    status TEXT NOT NULL,
    priority TEXT NOT NULL,
    playbook TEXT NOT NULL,
    rationale TEXT NOT NULL DEFAULT '',
    blocked_reason TEXT NOT NULL DEFAULT '',
    owner_action TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (rubric_ref) REFERENCES rubric_item(item_id)
);
CREATE TABLE IF NOT EXISTS gap_evidence (
    gap_id TEXT NOT NULL,
    ref_id TEXT NOT NULL,
    PRIMARY KEY (gap_id, ref_id),
    FOREIGN KEY (gap_id) REFERENCES gap_item(gap_id),
    FOREIGN KEY (ref_id) REFERENCES evidence_ref(ref_id)
);
CREATE TABLE IF NOT EXISTS draft_artifact (
    artifact_id TEXT PRIMARY KEY,
    gap_id TEXT NOT NULL,
    path TEXT NOT NULL,
    version INTEGER NOT NULL DEFAULT 1,
    self_check TEXT NOT NULL DEFAULT '',
    approval_status TEXT NOT NULL DEFAULT 'PENDING',
    created_at TEXT NOT NULL,
    FOREIGN KEY (gap_id) REFERENCES gap_item(gap_id)
);
CREATE TABLE IF NOT EXISTS approval (
    approval_id TEXT PRIMARY KEY,
    artifact_id TEXT NOT NULL DEFAULT '',
    gap_id TEXT NOT NULL,
    gate_level TEXT NOT NULL,
    decision TEXT NOT NULL,
    reviewer TEXT NOT NULL,
    comment TEXT NOT NULL DEFAULT '',
    evidence_ids TEXT NOT NULL DEFAULT '[]',
    created_at TEXT NOT NULL,
    FOREIGN KEY (gap_id) REFERENCES gap_item(gap_id)
);
CREATE TABLE IF NOT EXISTS run_log (
    run_id TEXT PRIMARY KEY,
    trace_id TEXT NOT NULL,
    started_at TEXT NOT NULL,
    finished_at TEXT NOT NULL DEFAULT '',
    steps TEXT NOT NULL DEFAULT '[]',
    outcome TEXT NOT NULL DEFAULT 'RUNNING'
);
CREATE TABLE IF NOT EXISTS tool_call (
    call_id INTEGER PRIMARY KEY AUTOINCREMENT,
    run_id TEXT NOT NULL DEFAULT '',
    tool_name TEXT NOT NULL,
    gate_level TEXT NOT NULL,
    approved INTEGER NOT NULL DEFAULT 0,
    ok INTEGER NOT NULL DEFAULT 0,
    detail TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS decision_log (
    decision_id TEXT PRIMARY KEY,
    gap_id TEXT NOT NULL,
    rule TEXT NOT NULL,
    rationale TEXT NOT NULL,
    created_at TEXT NOT NULL
);
"""


class LedgerStore:
    """缺口台账存储。

    Args:
        db_path: SQLite 文件路径；父目录不存在时自动创建。
    """

    def __init__(self, db_path: Path) -> None:
        self._db_path = db_path
        self._db_path.parent.mkdir(parents=True, exist_ok=True)
        self._conn = sqlite3.connect(str(db_path))
        self._conn.row_factory = sqlite3.Row
        self._conn.execute("PRAGMA foreign_keys = ON")
        self._conn.executescript(_SCHEMA)
        self._conn.commit()

    def close(self) -> None:
        """关闭数据库连接。"""
        self._conn.close()

    def __enter__(self) -> "LedgerStore":
        return self

    def __exit__(self, exc_type: object, exc: object, tb: object) -> None:
        self.close()

    def save_rubric_items(self, items: list[RubricItem]) -> None:
        """保存课程要求条目。"""
        with self._conn:
            self._conn.executemany(
                "INSERT OR REPLACE INTO rubric_item(item_id, section, text, mandatory) "
                "VALUES (?, ?, ?, ?)",
                [(item.item_id, item.section, item.text, int(item.mandatory)) for item in items],
            )

    def save_evidence(self, refs: list[EvidenceRef]) -> None:
        """保存证据引用。"""
        with self._conn:
            self._conn.executemany(
                "INSERT OR REPLACE INTO evidence_ref"
                "(ref_id, path, sha256, kind, captured_at, source_run) "
                "VALUES (?, ?, ?, ?, ?, ?)",
                [
                    (ref.ref_id, ref.path, ref.sha256, ref.kind.value, ref.captured_at,
                     ref.source_run)
                    for ref in refs
                ],
            )

    def save_gaps(self, gaps: list[GapItem]) -> None:
        """保存缺口条目及其证据关联。"""
        with self._conn:
            for gap in gaps:
                self._conn.execute(
                    "INSERT OR REPLACE INTO gap_item"
                    "(gap_id, rubric_ref, category, title, status, priority, playbook, "
                    "rationale, blocked_reason, owner_action, created_at, updated_at) "
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    (
                        gap.gap_id,
                        gap.rubric_ref,
                        gap.category,
                        gap.title,
                        gap.status.value,
                        gap.priority.value,
                        gap.playbook,
                        gap.rationale,
                        gap.blocked_reason,
                        gap.owner_action,
                        gap.created_at,
                        gap.updated_at,
                    ),
                )
                self._conn.execute(
                    "DELETE FROM gap_evidence WHERE gap_id = ?", (gap.gap_id,)
                )
                for ref_id in gap.evidence_refs:
                    self._conn.execute(
                        "INSERT OR IGNORE INTO gap_evidence(gap_id, ref_id) VALUES (?, ?)",
                        (gap.gap_id, ref_id),
                    )

    def _row_to_gap(self, row: sqlite3.Row) -> GapItem:
        """将数据库行转换为 :class:`GapItem`。"""
        refs = [
            item["ref_id"]
            for item in self._conn.execute(
                "SELECT ref_id FROM gap_evidence WHERE gap_id = ? ORDER BY ref_id",
                (row["gap_id"],),
            )
        ]
        return GapItem(
            gap_id=row["gap_id"],
            rubric_ref=row["rubric_ref"],
            category=row["category"],
            title=row["title"],
            status=GapStatus(row["status"]),
            priority=Priority(row["priority"]),
            playbook=row["playbook"],
            evidence_refs=refs,
            rationale=row["rationale"],
            blocked_reason=row["blocked_reason"],
            owner_action=row["owner_action"],
            created_at=row["created_at"],
            updated_at=row["updated_at"],
        )

    def list_gaps(
        self,
        priority: Priority | None = None,
        status: GapStatus | None = None,
    ) -> list[GapItem]:
        """按条件查询缺口。

        Args:
            priority: 可选优先级过滤。
            status: 可选状态过滤。

        Returns:
            缺口列表，按优先级与编号排序。
        """
        clauses: list[str] = []
        params: list[str] = []
        if priority is not None:
            clauses.append("priority = ?")
            params.append(priority.value)
        if status is not None:
            clauses.append("status = ?")
            params.append(status.value)
        where = f" WHERE {' AND '.join(clauses)}" if clauses else ""
        rows = self._conn.execute(
            f"SELECT * FROM gap_item{where} ORDER BY priority, gap_id", params
        ).fetchall()
        return [self._row_to_gap(row) for row in rows]

    def get_gap(self, gap_id: str) -> GapItem | None:
        """按编号获取缺口。"""
        row = self._conn.execute(
            "SELECT * FROM gap_item WHERE gap_id = ?", (gap_id,)
        ).fetchone()
        return self._row_to_gap(row) if row else None

    def update_gap_status(self, gap_id: str, new_status: GapStatus) -> GapItem:
        """校验并更新缺口状态。

        Args:
            gap_id: 缺口编号。
            new_status: 目标状态。

        Returns:
            更新后的缺口。

        Raises:
            KeyError: 缺口不存在时抛出。
            TransitionError: 状态迁移非法时抛出。
        """
        gap = self.get_gap(gap_id)
        if gap is None:
            raise KeyError(f"缺口不存在: {gap_id}")
        gap.transition(new_status)
        with self._conn:
            self._conn.execute(
                "UPDATE gap_item SET status = ?, updated_at = ? WHERE gap_id = ?",
                (gap.status.value, gap.updated_at, gap_id),
            )
        return gap

    def add_draft(self, draft: DraftArtifact) -> None:
        """保存草稿产物。"""
        with self._conn:
            self._conn.execute(
                "INSERT OR REPLACE INTO draft_artifact"
                "(artifact_id, gap_id, path, version, self_check, approval_status, created_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
                (
                    draft.artifact_id,
                    draft.gap_id,
                    draft.path,
                    draft.version,
                    draft.self_check,
                    draft.approval_status,
                    draft.created_at,
                ),
            )

    def list_drafts(self, gap_id: str | None = None) -> list[DraftArtifact]:
        """查询草稿产物。"""
        if gap_id is None:
            rows = self._conn.execute(
                "SELECT * FROM draft_artifact ORDER BY artifact_id"
            ).fetchall()
        else:
            rows = self._conn.execute(
                "SELECT * FROM draft_artifact WHERE gap_id = ? ORDER BY artifact_id", (gap_id,)
            ).fetchall()
        return [
            DraftArtifact(
                artifact_id=row["artifact_id"],
                gap_id=row["gap_id"],
                path=row["path"],
                version=row["version"],
                self_check=row["self_check"],
                approval_status=row["approval_status"],
                created_at=row["created_at"],
            )
            for row in rows
        ]

    def add_approval(self, approval: Approval) -> None:
        """保存人工审批记录。"""
        with self._conn:
            self._conn.execute(
                "INSERT OR REPLACE INTO approval"
                "(approval_id, artifact_id, gap_id, gate_level, decision, reviewer, "
                "comment, evidence_ids, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (
                    approval.approval_id,
                    approval.artifact_id,
                    approval.gap_id,
                    approval.gate_level.value,
                    approval.decision.value,
                    approval.reviewer,
                    approval.comment,
                    json.dumps(list(approval.evidence_ids), ensure_ascii=False),
                    approval.created_at,
                ),
            )

    def list_approvals(self, gap_id: str | None = None) -> list[Approval]:
        """查询审批记录。"""
        if gap_id is None:
            rows = self._conn.execute(
                "SELECT * FROM approval ORDER BY created_at, approval_id"
            ).fetchall()
        else:
            rows = self._conn.execute(
                "SELECT * FROM approval WHERE gap_id = ? ORDER BY created_at, approval_id",
                (gap_id,),
            ).fetchall()
        from gap_agent.models import ApprovalDecision

        return [
            Approval(
                approval_id=row["approval_id"],
                artifact_id=row["artifact_id"],
                gap_id=row["gap_id"],
                gate_level=GateLevel(row["gate_level"]),
                decision=ApprovalDecision(row["decision"]),
                reviewer=row["reviewer"],
                comment=row["comment"],
                evidence_ids=tuple(json.loads(row["evidence_ids"])),
                created_at=row["created_at"],
            )
            for row in rows
        ]

    def add_run_log(self, run: RunLog) -> None:
        """保存或更新运行日志。"""
        with self._conn:
            self._conn.execute(
                "INSERT OR REPLACE INTO run_log"
                "(run_id, trace_id, started_at, finished_at, steps, outcome) "
                "VALUES (?, ?, ?, ?, ?, ?)",
                (
                    run.run_id,
                    run.trace_id,
                    run.started_at,
                    run.finished_at,
                    json.dumps(run.steps, ensure_ascii=False),
                    run.outcome,
                ),
            )

    def get_run_log(self, run_id: str) -> RunLog | None:
        """读取运行日志。"""
        row = self._conn.execute(
            "SELECT * FROM run_log WHERE run_id = ?", (run_id,)
        ).fetchone()
        if row is None:
            return None
        return RunLog(
            run_id=row["run_id"],
            trace_id=row["trace_id"],
            started_at=row["started_at"],
            finished_at=row["finished_at"],
            steps=json.loads(row["steps"]),
            outcome=row["outcome"],
        )

    def add_tool_call(
        self,
        tool_name: str,
        gate_level: GateLevel,
        approved: bool,
        ok: bool,
        detail: str = "",
        run_id: str = "",
    ) -> None:
        """记录一次工具调用。"""
        with self._conn:
            self._conn.execute(
                "INSERT INTO tool_call"
                "(run_id, tool_name, gate_level, approved, ok, detail, created_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
                (run_id, tool_name, gate_level.value, int(approved), int(ok), detail,
                 utc_now_iso()),
            )

    def add_decision(self, decision: DecisionLog) -> None:
        """保存决策日志。"""
        with self._conn:
            self._conn.execute(
                "INSERT OR REPLACE INTO decision_log"
                "(decision_id, gap_id, rule, rationale, created_at) VALUES (?, ?, ?, ?, ?)",
                (
                    decision.decision_id,
                    decision.gap_id,
                    decision.rule,
                    decision.rationale,
                    decision.created_at,
                ),
            )

    def list_decisions(self, gap_id: str | None = None) -> list[DecisionLog]:
        """查询决策日志。"""
        if gap_id is None:
            rows = self._conn.execute(
                "SELECT * FROM decision_log ORDER BY decision_id"
            ).fetchall()
        else:
            rows = self._conn.execute(
                "SELECT * FROM decision_log WHERE gap_id = ? ORDER BY decision_id", (gap_id,)
            ).fetchall()
        return [
            DecisionLog(
                decision_id=row["decision_id"],
                gap_id=row["gap_id"],
                rule=row["rule"],
                rationale=row["rationale"],
                created_at=row["created_at"],
            )
            for row in rows
        ]

    def list_evidence(self) -> list[EvidenceRef]:
        """查询证据引用。"""
        rows = self._conn.execute("SELECT * FROM evidence_ref ORDER BY ref_id").fetchall()
        return [
            EvidenceRef(
                ref_id=row["ref_id"],
                path=row["path"],
                sha256=row["sha256"],
                kind=EvidenceKind(row["kind"]),
                captured_at=row["captured_at"],
                source_run=row["source_run"],
            )
            for row in rows
        ]
