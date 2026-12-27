"""EGCA 命令行入口。

提供 ``scan/ledger/plan/draft/check/approve/run/board/tools`` 子命令。
默认路径按仓库根目录推导：工作区 ``../code``、证据 ``../.qoder_state``、
台账与暂存位于 ``../.qoder_state/gap_agent/``，可用参数覆盖。
"""

from __future__ import annotations

import argparse
import logging
import sys
from pathlib import Path
from typing import Sequence

from gap_agent.gatekeeper import GateKeeper
from gap_agent.ledger import LedgerStore
from gap_agent.models import GapStatus, Priority
from gap_agent.orchestrator import AgentConfig, AgentOrchestrator
from gap_agent.selfcheck import check_contract_consistency
from gap_agent.tools import ToolRegistry

LOGGER = logging.getLogger(__name__)


def _build_parser() -> argparse.ArgumentParser:
    """构建命令行参数解析器。"""
    parser = argparse.ArgumentParser(prog="gap_agent", description="E 模块结题缺口补齐 Agent")
    parser.add_argument("--repo", default=".", help="代码仓库根目录")
    parser.add_argument("--workspace", default="", help="工作区文档目录（默认 ../code）")
    parser.add_argument("--evidence", default="", help="证据目录（默认 ../.qoder_state）")
    parser.add_argument("--rubric", default="", help="课程要求 docx 路径")
    parser.add_argument("--db", default="", help="SQLite 台账路径")
    parser.add_argument("--staging", default="", help="暂存草稿目录")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("scan", help="扫描并生成缺口台账")
    ledger_parser = sub.add_parser("ledger", help="查看缺口台账")
    ledger_parser.add_argument("--priority", choices=[p.value for p in Priority], default=None)
    ledger_parser.add_argument("--json", action="store_true", help="以 JSON 输出")
    sub.add_parser("plan", help="输出补齐计划（按优先级与依赖排序）")
    draft_parser = sub.add_parser("draft", help="起草缺口草稿并执行自检")
    draft_parser.add_argument("--limit", type=int, default=5, help="最多起草数量")
    sub.add_parser("check", help="执行契约与控制器一致性检查")
    approve_parser = sub.add_parser("approve", help="登记人工确认或否决")
    approve_parser.add_argument("--gap", required=True, help="缺口编号")
    approve_parser.add_argument("--decision", choices=["approve", "reject"], required=True)
    approve_parser.add_argument("--reviewer", default="组长", help="审批人")
    approve_parser.add_argument("--comment", default="", help="审批意见")
    approve_parser.add_argument("--evidence", action="append", default=[], help="证据编号")
    run_parser = sub.add_parser("run", help="执行一次完整主循环")
    run_parser.add_argument("--limit", type=int, default=5, help="最多起草数量")
    sub.add_parser("board", help="输出缺口看板")
    sub.add_parser("tools", help="输出工具目录")
    return parser


def _resolve_config(args: argparse.Namespace) -> AgentConfig:
    """根据命令行参数与默认约定构造配置。"""
    repo_root = Path(args.repo).resolve()
    workspace_root = Path(args.workspace).resolve() if args.workspace else repo_root.parent / "code"
    evidence_root = (
        Path(args.evidence).resolve() if args.evidence else repo_root.parent / ".qoder_state"
    )
    rubric_path = (
        Path(args.rubric).resolve()
        if args.rubric
        else workspace_root / "《软件工程》课程结业报告要求.docx"
    )
    agent_dir = evidence_root / "gap_agent"
    ledger_path = Path(args.db).resolve() if args.db else agent_dir / "ledger.sqlite3"
    staging_dir = Path(args.staging).resolve() if args.staging else agent_dir / "staging"
    return AgentConfig(
        workspace_root=workspace_root,
        repo_root=repo_root,
        evidence_root=evidence_root,
        rubric_path=rubric_path,
        ledger_path=ledger_path,
        staging_dir=staging_dir,
    )


def _cmd_scan(orchestrator: AgentOrchestrator) -> int:
    """执行 scan 子命令。"""
    snapshot, items = orchestrator.sense()
    gaps = orchestrator.decide(snapshot, items)
    sys.stdout.write(
        f"课程要求={len(items)} 证据={len(snapshot.all_refs())} 缺口={len(gaps)}\n"
    )
    return 0


def _cmd_ledger(args: argparse.Namespace, ledger: LedgerStore) -> int:
    """执行 ledger 子命令。"""
    priority = Priority(args.priority) if args.priority else None
    gaps = ledger.list_gaps(priority=priority)
    if args.json:
        import json

        payload = [
            {
                "gap_id": gap.gap_id,
                "priority": gap.priority.value,
                "status": gap.status.value,
                "playbook": gap.playbook,
                "title": gap.title,
                "blocked_reason": gap.blocked_reason,
            }
            for gap in gaps
        ]
        sys.stdout.write(json.dumps(payload, ensure_ascii=False, indent=2) + "\n")
        return 0
    for gap in gaps:
        sys.stdout.write(
            f"{gap.gap_id} [{gap.priority.value}] [{gap.status.value}] "
            f"{gap.playbook} {gap.title}\n"
        )
    return 0


def _cmd_plan(ledger: LedgerStore) -> int:
    """执行 plan 子命令。"""
    from gap_agent.coverage import topological_order

    for gap in topological_order(ledger.list_gaps()):
        sys.stdout.write(
            f"{gap.priority.value} {gap.gap_id} -> {gap.playbook} "
            f"({gap.status.value}) {gap.title}\n"
        )
    return 0


def _cmd_draft(orchestrator: AgentOrchestrator, limit: int) -> int:
    """执行 draft 子命令。"""
    summary = orchestrator.run_once(limit=limit)
    sys.stdout.write(
        f"run={summary.run_id} gaps={summary.gap_count} drafted={len(summary.drafted)} "
        f"passed={summary.self_check_passed} blocked={summary.blocked_count}\n"
    )
    return 0


def _cmd_check(config: AgentConfig) -> int:
    """执行 check 子命令。"""
    contract = config.repo_root / "contracts" / "openapi" / "module-e.yaml"
    controllers = config.repo_root / "services" / "governance-service" / "src" / "main" / "java"
    result = check_contract_consistency(contract, controllers)
    sys.stdout.write(f"{result.name} passed={result.passed} {list(result.details)}\n")
    return 0 if result.passed else 1


def _cmd_approve(args: argparse.Namespace, orchestrator: AgentOrchestrator) -> int:
    """执行 approve 子命令。"""
    approval = orchestrator.approve(
        args.gap,
        approved=args.decision == "approve",
        reviewer=args.reviewer,
        comment=args.comment,
        evidence_ids=tuple(args.evidence),
    )
    sys.stdout.write(
        f"approval={approval.approval_id} decision={approval.decision.value} "
        f"level={approval.gate_level.value}\n"
    )
    return 0


def _cmd_tools(config: AgentConfig) -> int:
    """执行 tools 子命令。"""
    with LedgerStore(config.ledger_path) as ledger:
        registry = ToolRegistry(ledger, GateKeeper(ledger), config.staging_dir)
        sys.stdout.write(registry.dump_tool_catalog() + "\n")
    return 0


def main(argv: Sequence[str] | None = None) -> int:
    """CLI 主函数。

    Args:
        argv: 命令行参数列表；默认读取 ``sys.argv``。

    Returns:
        进程退出码。
    """
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s")
    parser = _build_parser()
    args = parser.parse_args(argv)
    config = _resolve_config(args)
    if args.command == "tools":
        return _cmd_tools(config)
    if args.command == "check":
        return _cmd_check(config)
    orchestrator = AgentOrchestrator(config)
    try:
        if args.command == "scan":
            return _cmd_scan(orchestrator)
        if args.command == "ledger":
            return _cmd_ledger(args, orchestrator.ledger)
        if args.command == "plan":
            return _cmd_plan(orchestrator.ledger)
        if args.command == "draft":
            return _cmd_draft(orchestrator, args.limit)
        if args.command == "approve":
            return _cmd_approve(args, orchestrator)
        if args.command == "run":
            return _cmd_draft(orchestrator, args.limit)
        if args.command == "board":
            sys.stdout.write(orchestrator.board_text() + "\n")
            return 0
        parser.print_help()
        return 2
    finally:
        orchestrator.close()


if __name__ == "__main__":
    raise SystemExit(main())
