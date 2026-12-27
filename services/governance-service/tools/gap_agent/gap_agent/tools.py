"""EGCA 工具注册表。

工具分为只读/校验（L0 自动）与受控写入（L1/L2/L3，需人工确认）。
所有调用记录到台账 ``tool_call`` 表；写入类工具默认只写入暂存目录或返回
dry-run 计划，不直接操作外部平台。
"""

from __future__ import annotations

import csv
import json
import logging
import py_compile
import re
import sqlite3
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable

from gap_agent.gatekeeper import GateKeeper
from gap_agent.ledger import LedgerStore
from gap_agent.models import GateLevel, Priority
from gap_agent.rubric import parse_rubric_docx
from gap_agent.scanner import (
    RepoFacts,
    extract_code_facts,
    scan_evidence,
    scan_repo,
    scan_workspace_docs,
)
from gap_agent.selfcheck import (
    check_citations,
    check_contract_consistency,
    check_no_fabrication,
    check_sections,
)

LOGGER = logging.getLogger(__name__)

ToolHandler = Callable[..., dict[str, Any]]


@dataclass(frozen=True)
class ToolResult:
    """工具调用结果。

    Attributes:
        ok: 是否成功。
        data: 返回数据。
        error: 错误信息。
        gate_level: 门禁级别。
    """

    ok: bool
    data: dict[str, Any]
    error: str = ""
    gate_level: GateLevel = GateLevel.L0_AUTO


class ToolRegistry:
    """工具注册与受控调用。

    Args:
        ledger: 台账存储。
        gatekeeper: 人工门禁。
        staging_dir: 暂存目录，用于写入草稿与图表源文件。
    """

    def __init__(
        self,
        ledger: LedgerStore,
        gatekeeper: GateKeeper,
        staging_dir: Path,
    ) -> None:
        self._ledger = ledger
        self._gatekeeper = gatekeeper
        self._staging_dir = staging_dir
        self._handlers: dict[str, ToolHandler] = {}
        self._descriptions: dict[str, str] = {}
        self._register_defaults()

    def register(self, name: str, description: str, handler: ToolHandler) -> None:
        """注册工具。"""
        self._handlers[name] = handler
        self._descriptions[name] = description

    def names(self) -> list[str]:
        """返回已注册工具名称。"""
        return sorted(self._handlers)

    def describe(self) -> dict[str, str]:
        """返回工具描述映射。"""
        return dict(self._descriptions)

    def call(
        self,
        name: str,
        *,
        approved: bool = False,
        evidence_ids: tuple[str, ...] = (),
        run_id: str = "",
        **kwargs: Any,
    ) -> ToolResult:
        """按门禁调用工具。

        Args:
            name: 工具名称。
            approved: 是否已获人工确认。
            evidence_ids: 证据编号（L3 必填）。
            run_id: 关联运行编号。
            **kwargs: 工具参数。

        Returns:
            :class:`ToolResult`。
        """
        level = self._gatekeeper.classify(name)
        if name not in self._handlers:
            self._ledger.add_tool_call(name, level, approved, False, "unknown tool", run_id)
            return ToolResult(False, {}, f"未注册工具: {name}", level)
        try:
            self._gatekeeper.require(name, str(kwargs.get("gap_id", "")), approved=approved,
                                     evidence_ids=evidence_ids)
        except PermissionError as exc:
            self._ledger.add_tool_call(name, level, approved, False, str(exc), run_id)
            return ToolResult(False, {}, str(exc), level)
        try:
            data = self._handlers[name](**kwargs)
        except (KeyError, ValueError, OSError, TypeError, sqlite3.Error) as exc:
            LOGGER.warning("工具执行失败 tool=%s error=%s", name, exc)
            self._ledger.add_tool_call(name, level, approved, False, str(exc), run_id)
            return ToolResult(False, {}, str(exc), level)
        self._ledger.add_tool_call(name, level, approved, True, "", run_id)
        return ToolResult(True, data, "", level)

    def _register_defaults(self) -> None:
        """注册内置工具。"""
        self.register("parse_rubric", "解析课程要求 docx", self._parse_rubric)
        self.register("inventory_docs", "扫描工作区文档", self._inventory_docs)
        self.register("scan_repo_state", "扫描代码仓库事实", self._scan_repo_state)
        self.register("extract_code_facts", "抽取治理服务代码事实", self._extract_code_facts)
        self.register("read_evidence", "扫描执行证据目录", self._read_evidence)
        self.register("diff_consistency", "检查契约与控制器一致性", self._diff_consistency)
        self.register("run_local_checks", "运行本地语法检查或测试", self._run_local_checks)
        self.register("query_ledger", "查询缺口台账", self._query_ledger)
        self.register("rubric_lint", "检查草稿章节完整性", self._rubric_lint)
        self.register("citation_check", "检查草稿证据引用", self._citation_check)
        self.register("no_fabrication_check", "检查无证据结论性表述", self._no_fabrication_check)
        self.register("contract_lint", "检查契约路径一致性", self._contract_lint)
        self.register("draft_artifact", "写入暂存草稿", self._draft_artifact)
        self.register("render_diagram", "写入图表源文件", self._render_diagram)
        self.register("update_trace_matrix", "写入追踪矩阵", self._update_trace_matrix)
        self.register("create_branch_and_pr", "生成建分支与 PR 计划", self._create_branch_and_pr)
        self.register("writeback_workitems", "生成 CodeArts 回写计划", self._writeback_workitems)

    def _parse_rubric(self, rubric_path: str) -> dict[str, Any]:
        """解析课程要求 docx。"""
        items = parse_rubric_docx(Path(rubric_path))
        return {
            "count": len(items),
            "items": [
                {"item_id": item.item_id, "section": item.section, "text": item.text}
                for item in items
            ],
        }

    def _extract_code_facts(self, repo_root: str) -> dict[str, Any]:
        """抽取治理服务代码事实。"""
        facts = extract_code_facts(Path(repo_root))
        return {
            "classes": list(facts.classes),
            "public_method_count": facts.public_method_count,
            "endpoint_count": facts.endpoint_count,
            "migrations": list(facts.migrations),
            "test_file_count": facts.test_file_count,
        }

    def _run_local_checks(self, kind: str, target: str = "") -> dict[str, Any]:
        """运行受限的本地检查：py_compile 或 pytest。"""
        if kind == "py_compile":
            root = Path(target) if target else Path(__file__).resolve().parent
            files = sorted(root.rglob("*.py")) if root.is_dir() else [root]
            compiled = 0
            try:
                for path in files:
                    py_compile.compile(str(path), doraise=True)
                    compiled += 1
            except py_compile.PyCompileError as exc:
                return {"ok": False, "error": str(exc)}
            return {"ok": True, "files": compiled}
        if kind == "pytest":
            project_root = Path(__file__).resolve().parents[1]
            command = [sys.executable, "-m", "pytest", target or "tests", "-q"]
            try:
                completed = subprocess.run(
                    command,
                    cwd=project_root,
                    capture_output=True,
                    text=True,
                    timeout=120,
                    check=False,
                )
            except subprocess.TimeoutExpired:
                return {"ok": False, "error": "pytest timeout"}
            tail = (completed.stdout + completed.stderr)[-500:]
            return {"ok": completed.returncode == 0, "returncode": completed.returncode,
                    "output_tail": tail}
        raise ValueError(f"不支持的本地检查类型: {kind}")

    def _inventory_docs(self, workspace_root: str, limit: int = 50) -> dict[str, Any]:
        """扫描工作区文档。"""
        refs, texts = scan_workspace_docs(Path(workspace_root), limit)
        return {"count": len(refs), "refs": [ref.ref_id for ref in refs], "texts": len(texts)}

    def _scan_repo_state(self, repo_root: str) -> dict[str, Any]:
        """扫描仓库事实。"""
        facts: RepoFacts = scan_repo(Path(repo_root))
        return {
            "branch": facts.branch,
            "head": facts.head,
            "dirty": facts.dirty,
            "contract_paths": list(facts.contract_paths),
            "migration_count": facts.migration_count,
            "test_file_count": facts.test_file_count,
            "source_file_count": facts.source_file_count,
        }

    def _read_evidence(self, evidence_root: str, limit: int = 50) -> dict[str, Any]:
        """扫描执行证据。"""
        refs = scan_evidence(Path(evidence_root), limit)
        return {"count": len(refs), "refs": [ref.ref_id for ref in refs]}

    def _diff_consistency(self, contract_path: str, controller_dir: str) -> dict[str, Any]:
        """检查契约与控制器一致性。"""
        result = check_contract_consistency(Path(contract_path), Path(controller_dir))
        return {"name": result.name, "passed": result.passed, "details": list(result.details)}

    def _query_ledger(self, priority: str | None = None) -> dict[str, Any]:
        """查询缺口台账。"""
        prio = Priority(priority) if priority else None
        gaps = self._ledger.list_gaps(priority=prio)
        return {
            "count": len(gaps),
            "gaps": [
                {
                    "gap_id": gap.gap_id,
                    "title": gap.title,
                    "priority": gap.priority.value,
                    "status": gap.status.value,
                }
                for gap in gaps
            ],
        }

    def _rubric_lint(self, draft_text: str, sections: list[str]) -> dict[str, Any]:
        """检查草稿章节。"""
        result = check_sections(draft_text, sections)
        return {"name": result.name, "passed": result.passed, "details": list(result.details)}

    def _citation_check(
        self, draft_text: str, known_evidence_ids: list[str]
    ) -> dict[str, Any]:
        """检查草稿引用。"""
        result = check_citations(draft_text, known_evidence_ids)
        return {"name": result.name, "passed": result.passed, "details": list(result.details)}

    def _no_fabrication_check(self, draft_text: str) -> dict[str, Any]:
        """检查无证据结论性表述。"""
        result = check_no_fabrication(draft_text)
        return {"name": result.name, "passed": result.passed, "details": list(result.details)}

    def _contract_lint(self, contract_path: str, controller_dir: str) -> dict[str, Any]:
        """检查契约路径一致性。"""
        result = check_contract_consistency(Path(contract_path), Path(controller_dir))
        return {"name": result.name, "passed": result.passed, "details": list(result.details)}

    def _draft_artifact(self, gap_id: str, content: str) -> dict[str, Any]:
        """写入暂存草稿（gap_id 仅允许字母、数字、下划线与连字符）。"""
        if not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", gap_id):
            raise ValueError(f"非法缺口编号: {gap_id}")
        self._staging_dir.mkdir(parents=True, exist_ok=True)
        target = self._staging_dir / f"{gap_id}.md"
        target.write_text(content, encoding="utf-8")
        return {"path": str(target), "bytes": len(content.encode("utf-8"))}

    def _render_diagram(self, name: str, content: str) -> dict[str, Any]:
        """写入 Mermaid 图表源文件。"""
        self._staging_dir.mkdir(parents=True, exist_ok=True)
        safe_name = "".join(ch for ch in name if ch.isalnum() or ch in "-_") or "diagram"
        target = self._staging_dir / f"{safe_name}.mmd"
        target.write_text(content, encoding="utf-8")
        return {"path": str(target)}

    def _update_trace_matrix(self, rows: list[dict[str, str]]) -> dict[str, Any]:
        """写入追踪矩阵 CSV。"""
        self._staging_dir.mkdir(parents=True, exist_ok=True)
        target = self._staging_dir / "traceability.csv"
        with target.open("w", encoding="utf-8", newline="") as handle:
            writer = csv.DictWriter(handle, fieldnames=["gap_id", "rubric_ref", "playbook",
                                                        "status"])
            writer.writeheader()
            writer.writerows(rows)
        return {"path": str(target), "rows": len(rows)}

    def _create_branch_and_pr(self, branch: str, title: str, body: str) -> dict[str, Any]:
        """返回建分支与 PR 的 dry-run 计划，不执行外部写入。"""
        return {
            "dry_run": True,
            "action": "create_branch_and_pr",
            "branch": branch,
            "title": title,
            "body_preview": body[:200],
        }

    def _writeback_workitems(self, workitem_id: str, comment: str) -> dict[str, Any]:
        """返回 CodeArts 回写 dry-run 计划。"""
        return {
            "dry_run": True,
            "action": "writeback_workitems",
            "workitem_id": workitem_id,
            "comment_preview": comment[:200],
        }

    def dump_tool_catalog(self) -> str:
        """输出工具目录 JSON，便于文档与自检引用。"""
        catalog = {
            name: {
                "description": self._descriptions[name],
                "gate_level": self._gatekeeper.classify(name).value,
            }
            for name in self.names()
        }
        return json.dumps(catalog, ensure_ascii=False, indent=2)
