"""CLI 子命令测试。"""

from __future__ import annotations

from pathlib import Path
from typing import Callable

from gap_agent.cli import main


def _base_args(tmp_path: Path, docx_factory: Callable[[str, list[str]], Path]) -> list[str]:
    """构造 CLI 公共参数。"""
    workspace = tmp_path / "workspace"
    workspace.mkdir(exist_ok=True)
    rubric = docx_factory(
        "workspace/rubric.docx",
        ["五、Agent（智能体）要素要求", "Agent 须绘制状态图并说明感知—决策—行动"],
    )
    repo = tmp_path / "repo"
    repo.mkdir(exist_ok=True)
    evidence = tmp_path / "evidence"
    evidence.mkdir(exist_ok=True)
    return [
        "--repo", str(repo),
        "--workspace", str(workspace),
        "--evidence", str(evidence),
        "--rubric", str(rubric),
        "--db", str(tmp_path / "gap_agent" / "ledger.sqlite3"),
        "--staging", str(tmp_path / "gap_agent" / "staging"),
    ]


def test_cli_scan_ledger_board(
    tmp_path: Path, docx_factory: Callable[[str, list[str]], Path], capsys
) -> None:
    args = _base_args(tmp_path, docx_factory)
    assert main([*args, "scan"]) == 0
    out = capsys.readouterr().out
    assert "课程要求=1" in out
    assert main([*args, "ledger"]) == 0
    assert "G-0001" in capsys.readouterr().out
    assert main([*args, "board"]) == 0
    assert "EGCA 缺口看板" in capsys.readouterr().out


def test_cli_tools_and_check(
    tmp_path: Path, docx_factory: Callable[[str, list[str]], Path], capsys
) -> None:
    args = _base_args(tmp_path, docx_factory)
    assert main([*args, "tools"]) == 0
    assert "scan_repo_state" in capsys.readouterr().out
    assert main([*args, "check"]) == 1
    assert "contract_lint" in capsys.readouterr().out


def test_cli_run_and_plan(
    tmp_path: Path, docx_factory: Callable[[str, list[str]], Path], capsys
) -> None:
    args = _base_args(tmp_path, docx_factory)
    assert main([*args, "run", "--limit", "1"]) == 0
    assert "drafted=" in capsys.readouterr().out
    assert main([*args, "plan"]) == 0
    assert "PB-AGENT" in capsys.readouterr().out
