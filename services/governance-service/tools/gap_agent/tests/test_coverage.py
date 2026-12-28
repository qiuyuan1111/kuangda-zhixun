"""覆盖矩阵、缺口识别与排序测试。"""

from __future__ import annotations

from gap_agent.coverage import (
    CoverageStatus,
    assign_priority,
    build_coverage,
    classify_category,
    evaluate_requirement,
    required_terms,
    topological_order,
)
from gap_agent.models import GapItem, GapStatus, Priority, RubricItem
from gap_agent.scanner import ScanSnapshot


def test_classify_category_matches_keywords() -> None:
    assert classify_category("须将 Agent 表示为参与者或独立用例") == "AGENT"
    assert classify_category("编写测试报告与缺陷记录表") == "TEST"
    assert classify_category("绘制模块结构图与包图") == "ARCH"
    assert classify_category("说明文档与系统一致") == "CONSIST"


def test_required_terms_extracts_domain_terms() -> None:
    terms = required_terms("Agent 须绘制状态图并说明感知—决策—行动")
    assert "Agent" in terms
    assert "状态图" in terms


def test_evaluate_requirement_missing_agent_and_blocked_demo() -> None:
    agent_item = RubricItem("R-001", "五", "Agent 须绘制状态图并说明感知—决策—行动")
    entry = evaluate_requirement(agent_item, "普通文档内容", "")
    assert entry.status is CoverageStatus.MISSING
    assert entry.category == "AGENT"
    assert assign_priority(entry) is Priority.P0
    demo_item = RubricItem("R-002", "十二", "交付部署文档与部署包或可访问的演示地址")
    blocked = evaluate_requirement(demo_item, "部署文档", "")
    assert blocked.status is CoverageStatus.BLOCKED
    assert assign_priority(blocked) is Priority.P2


def test_build_coverage_generates_gaps_and_skips_covered() -> None:
    items = [
        RubricItem("R-001", "五", "Agent 须绘制状态图并说明感知—决策—行动"),
        RubricItem("R-002", "七", "绘制顶层数据流图、数据字典与 ERD"),
        RubricItem("R-003", "一", "个人独立完成"),
    ]
    snapshot = ScanSnapshot(doc_texts={"doc.md": "Agent 状态图 数据流图 数据字典 ERD"})
    report = build_coverage(items, snapshot)
    assert report.summary()["PRESENT"] == 2
    assert report.summary()["SKIPPED"] == 1
    assert report.gaps == []


def test_build_coverage_creates_gap_for_partial() -> None:
    items = [RubricItem("R-001", "九", "详细设计须给出 PDL 伪代码与设计模式表")]
    snapshot = ScanSnapshot(doc_texts={"doc.md": "本文包含设计模式表"})
    report = build_coverage(items, snapshot)
    assert len(report.gaps) == 1
    gap = report.gaps[0]
    assert gap.category == "DETAIL"
    assert gap.priority is Priority.P0
    assert gap.playbook == "PB-DETAIL"
    assert gap.status is GapStatus.NEW


def test_topological_order_respects_playbook_dependencies() -> None:
    report_gap = GapItem("G-1", "R-1", "REPORT", "报告", playbook="PB-REPORT",
                         priority=Priority.P0)
    test_gap = GapItem("G-2", "R-2", "TEST", "测试", playbook="PB-TEST",
                       priority=Priority.P0)
    agent_gap = GapItem("G-3", "R-3", "AGENT", "Agent", playbook="PB-AGENT",
                        priority=Priority.P0)
    blocked = GapItem("G-4", "R-4", "DEPLOY", "部署", playbook="PB-DEPLOY",
                      status=GapStatus.BLOCKED, priority=Priority.P2)
    ordered = topological_order([report_gap, test_gap, agent_gap, blocked])
    ids = [gap.gap_id for gap in ordered]
    assert ids.index("G-3") < ids.index("G-2") < ids.index("G-1")
    assert ids[-1] == "G-4"
