"""Playbook 注册与草稿渲染测试。"""

from __future__ import annotations

from gap_agent.models import EvidenceKind, EvidenceRef, GapItem, Priority
from gap_agent.playbooks import PlaybookRegistry


def test_registry_has_all_playbooks() -> None:
    registry = PlaybookRegistry()
    assert registry.list_ids() == [
        "PB-AGENT",
        "PB-ARCH",
        "PB-CODE",
        "PB-CONSIST",
        "PB-DEPLOY",
        "PB-DETAIL",
        "PB-REPORT",
        "PB-SA-OOA",
        "PB-TEST",
    ]
    assert registry.dependencies("PB-REPORT") == ("PB-TEST", "PB-DEPLOY", "PB-CONSIST")


def test_render_with_evidence_contains_sections_and_citations() -> None:
    registry = PlaybookRegistry()
    playbook = registry.get("PB-AGENT")
    gap = GapItem(
        "G-0001",
        "R-001",
        "AGENT",
        "Agent 缺口",
        priority=Priority.P0,
        playbook="PB-AGENT",
        rationale="文档未命中 Agent",
    )
    refs = [
        EvidenceRef(
            "E-0001", "evidence/tn.json", "abc", EvidenceKind.EVIDENCE, "2026-12-27T00:00:00Z"
        )
    ]
    text = playbook.render(gap, refs, context={"requirement": "Agent 须绘制状态图"})
    for section in playbook.spec.sections:
        assert f"## {section}" in text
    assert "[E:E-0001]" in text
    assert "要求原文: Agent 须绘制状态图" in text
    assert "待补充" not in text


def test_render_without_evidence_marks_pending() -> None:
    registry = PlaybookRegistry()
    gap = GapItem("G-0002", "R-002", "DETAIL", "详细设计缺口", playbook="PB-DETAIL")
    text = registry.get("PB-DETAIL").render(gap, [])
    assert "[E:待补充]" in text
    assert "待人工确认" in text
