"""自检链测试：章节、引用、防造假与契约一致性。"""

from __future__ import annotations

from pathlib import Path

from gap_agent.selfcheck import (
    SelfChecker,
    check_citations,
    check_contract_consistency,
    check_no_fabrication,
    check_sections,
    extract_controller_paths,
    extract_openapi_paths,
)


def test_check_sections_detects_missing() -> None:
    result = check_sections("# 标题\n## 已存在", ["已存在", "缺失章节"])
    assert not result.passed
    assert "缺失章节" in result.details[0]


def test_check_citations_valid_unknown_and_pending() -> None:
    assert not check_citations("无引用文本", ["E-0001"]).passed
    assert not check_citations("结论 [E:待补充]", ["E-0001"]).passed
    unknown = check_citations("结论 [E:E-9999]", ["E-0001"])
    assert not unknown.passed
    valid = check_citations("结论 [E:E-0001]", ["E-0001"])
    assert valid.passed


def test_no_fabrication_flags_unbacked_claim() -> None:
    bad = check_no_fabrication("- 测试全部通过\n")
    assert not bad.passed
    good = check_no_fabrication("- 测试全部通过 [E:E-0001]\n")
    assert good.passed


def test_self_checker_aggregates_results() -> None:
    draft = (
        "# 标题\n## 要求与现状\n- 内容 [E:E-0001]\n## 证据引用\n- 引用 [E:E-0001]\n"
        "## 待人工确认事项\n- 需确认 [E:E-0001]\n"
    )
    checker = SelfChecker()
    report = checker.check(draft, ["要求与现状", "证据引用", "待人工确认事项"], ["E-0001"])
    assert report.passed
    assert report.failed_names() == []


def test_contract_consistency_detects_missing_mapping(tmp_path: Path) -> None:
    contract = tmp_path / "module-e.yaml"
    contract.write_text(
        "paths:\n  /api/v1/governance/tickets:\n    get: {}\n  /api/v1/governance/unknown:\n",
        encoding="utf-8",
    )
    controller_dir = tmp_path / "controllers"
    controller_dir.mkdir()
    (controller_dir / "TicketController.java").write_text(
        '@GetMapping(path = "/api/v1/governance/tickets")',
        encoding="utf-8",
    )
    assert "/api/v1/governance/tickets" in extract_openapi_paths(contract)
    assert "/api/v1/governance/tickets" in extract_controller_paths(controller_dir)
    result = check_contract_consistency(contract, controller_dir)
    assert not result.passed
    assert "unknown" in result.details[0]


def test_contract_consistency_passes_when_all_paths_present(tmp_path: Path) -> None:
    contract = tmp_path / "module-e.yaml"
    contract.write_text(
        "paths:\n  /api/v1/governance/tickets:\n    get: {}\n",
        encoding="utf-8",
    )
    controller_dir = tmp_path / "controllers"
    controller_dir.mkdir()
    (controller_dir / "TicketController.java").write_text(
        '@GetMapping(path = "/api/v1/governance/tickets")',
        encoding="utf-8",
    )
    assert check_contract_consistency(contract, controller_dir).passed
