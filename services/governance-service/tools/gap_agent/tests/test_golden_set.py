"""黄金集回放测试：验证 9 类课程要求缺口的识别、路由与优先级。"""

from __future__ import annotations

import json
from pathlib import Path

from gap_agent.coverage import build_coverage, topological_order
from gap_agent.models import GapStatus, Priority, RubricItem
from gap_agent.scanner import ScanSnapshot

_GOLDEN_PATH = Path(__file__).resolve().parent / "golden_set.json"


def _load_golden() -> list[dict[str, str]]:
    """读取黄金集条目。"""
    data = json.loads(_GOLDEN_PATH.read_text(encoding="utf-8"))
    return data["items"]


def test_golden_set_covers_nine_categories_and_thirty_items() -> None:
    items = _load_golden()
    assert len(items) >= 27
    assert len({item["category"] for item in items}) == 9
    assert len({item["playbook"] for item in items}) == 9


def test_golden_set_replay_matches_expected_gaps() -> None:
    golden = _load_golden()
    rubric_items = [
        RubricItem(item["id"], item["section"], item["text"]) for item in golden
    ]
    report = build_coverage(rubric_items, ScanSnapshot())
    assert len(report.gaps) == len(golden)
    gaps_by_rubric = {gap.rubric_ref: gap for gap in report.gaps}
    for item in golden:
        gap = gaps_by_rubric[item["id"]]
        assert gap.category == item["category"], item["id"]
        assert gap.playbook == item["playbook"], item["id"]
        assert gap.priority is Priority(item["priority"]), item["id"]
        expected_status = GapStatus.BLOCKED if item["status"] == "BLOCKED" else GapStatus.NEW
        assert gap.status is expected_status, item["id"]


def test_golden_set_topological_order_puts_blocked_last() -> None:
    golden = _load_golden()
    rubric_items = [
        RubricItem(item["id"], item["section"], item["text"]) for item in golden
    ]
    report = build_coverage(rubric_items, ScanSnapshot())
    ordered = topological_order(report.gaps)
    assert ordered[-1].status is GapStatus.BLOCKED
    playbook_order = [gap.playbook for gap in ordered]
    chain = ["PB-AGENT", "PB-SA-OOA", "PB-ARCH", "PB-DETAIL", "PB-TEST", "PB-REPORT"]
    first_indexes = [playbook_order.index(playbook) for playbook in chain]
    assert first_indexes == sorted(first_indexes)
    assert playbook_order.index("PB-CONSIST") < playbook_order.index("PB-DEPLOY")
    assert playbook_order.index("PB-DEPLOY") < playbook_order.index("PB-REPORT")
