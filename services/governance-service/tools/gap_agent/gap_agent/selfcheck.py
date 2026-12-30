"""EGCA 自检链：结构校验、引用校验、防造假校验与契约一致性校验。

自检在草稿进入人工复核前执行；任一检查失败则缺口退回 DRAFTING，
不允许把无证据的“通过/达标”结论写入交付材料。
"""

from __future__ import annotations

import logging
import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable

LOGGER = logging.getLogger(__name__)

_CITATION_PATTERN = re.compile(r"\[E:([^\]]+)\]")
_PASS_CLAIM_WORDS = ("通过", "达标", "已完成", "已实现", "已通过")
_OPENAPI_PATH_PATTERN = re.compile(r"^  (/[^:]+):\s*$")
_JAVA_MAPPING_PATTERN = re.compile(
    r"@(?:Get|Post|Put|Delete|Patch)Mapping\(\s*(?:path\s*=\s*)?([^,\)]+)"
)
_JAVA_CONSTANT_PATTERN = re.compile(
    r'static\s+final\s+String\s+([A-Z][A-Z0-9_]*)\s*=\s*"([^"]*)"'
)
_JAVA_STRING_LITERAL = re.compile(r'"([^"]*)"')
_JAVA_IDENTIFIER = re.compile(r"\b([A-Z][A-Z0-9_]*)\b")


@dataclass(frozen=True)
class CheckResult:
    """单项自检结果。

    Attributes:
        name: 检查名称。
        passed: 是否通过。
        details: 说明列表。
    """

    name: str
    passed: bool
    details: tuple[str, ...] = ()


@dataclass
class CheckReport:
    """自检汇总报告。

    Attributes:
        results: 单项结果列表。
    """

    results: list[CheckResult] = field(default_factory=list)

    @property
    def passed(self) -> bool:
        """全部检查是否通过。"""
        return all(result.passed for result in self.results)

    def failed_names(self) -> list[str]:
        """返回未通过的检查名称列表。"""
        return [result.name for result in self.results if not result.passed]

    def summary(self) -> str:
        """返回可写入台账的摘要字符串。"""
        parts = [
            f"{result.name}={'PASS' if result.passed else 'FAIL'}" for result in self.results
        ]
        return "; ".join(parts)


def check_sections(draft_text: str, required_sections: Iterable[str]) -> CheckResult:
    """检查草稿是否包含全部必需章节标题。

    Args:
        draft_text: 草稿文本。
        required_sections: 必需章节标题列表。

    Returns:
        :class:`CheckResult`。
    """
    missing = [
        section for section in required_sections if f"## {section}" not in draft_text
    ]
    if missing:
        return CheckResult("rubric_lint", False, (f"缺少章节: {', '.join(missing)}",))
    return CheckResult("rubric_lint", True, ("全部必需章节存在",))


def check_citations(draft_text: str, known_evidence_ids: Iterable[str]) -> CheckResult:
    """检查草稿引用是否存在且有效。

    Args:
        draft_text: 草稿文本。
        known_evidence_ids: 台账中存在的证据编号集合。

    Returns:
        :class:`CheckResult`。
    """
    known = set(known_evidence_ids)
    citations = _CITATION_PATTERN.findall(draft_text)
    if not citations:
        return CheckResult("citation_check", False, ("草稿未包含任何证据引用",))
    pending = [ref for ref in citations if ref == "待补充"]
    unknown = sorted({ref for ref in citations if ref not in known and ref != "待补充"})
    details: list[str] = []
    if pending:
        details.append("存在待补充引用占位")
    if unknown:
        details.append(f"未知证据编号: {', '.join(unknown)}")
    if details:
        return CheckResult("citation_check", False, tuple(details))
    return CheckResult("citation_check", True, (f"引用 {len(set(citations))} 个有效证据编号",))


def check_no_fabrication(draft_text: str) -> CheckResult:
    """检查“通过/达标/已完成”等结论性表述是否有有效证据引用。

    Args:
        draft_text: 草稿文本。

    Returns:
        :class:`CheckResult`。
    """
    violations: list[str] = []
    for line_no, line in enumerate(draft_text.splitlines(), start=1):
        if not any(word in line for word in _PASS_CLAIM_WORDS):
            continue
        citations = [ref for ref in _CITATION_PATTERN.findall(line) if ref != "待补充"]
        if not citations:
            violations.append(f"第 {line_no} 行无有效引用: {line.strip()[:60]}")
    if violations:
        return CheckResult("no_fabrication_check", False, tuple(violations))
    return CheckResult("no_fabrication_check", True, ("未发现无证据结论性表述",))


def extract_openapi_paths(contract_path: Path) -> set[str]:
    """从 OpenAPI YAML 中提取路径键。

    Args:
        contract_path: OpenAPI 契约文件路径。

    Returns:
        路径字符串集合；读取失败时返回空集合。
    """
    try:
        text = contract_path.read_text(encoding="utf-8")
    except OSError as exc:
        LOGGER.warning("读取契约失败 path=%s error=%s", contract_path, exc)
        return set()
    paths: set[str] = set()
    for line in text.splitlines():
        match = _OPENAPI_PATH_PATTERN.match(line)
        if match:
            paths.add(match.group(1).strip())
    return paths


def _resolve_java_path(expression: str, constants: dict[str, str]) -> str:
    """解析由字符串字面量与常量拼接而成的映射路径表达式。"""
    parts: list[str] = []
    for token in re.split(r"\s*\+\s*", expression.strip()):
        literal = _JAVA_STRING_LITERAL.fullmatch(token.strip())
        if literal:
            parts.append(literal.group(1))
            continue
        identifier = _JAVA_IDENTIFIER.fullmatch(token.strip())
        if identifier and identifier.group(1) in constants:
            parts.append(constants[identifier.group(1)])
            continue
        return ""
    return "".join(parts)


def extract_controller_paths(controller_dir: Path) -> set[str]:
    """从 Java 控制器源码中提取映射路径片段。

    Args:
        controller_dir: 控制器源码目录。

    Returns:
        路径片段集合；读取失败时返回空集合。
    """
    if not controller_dir.exists():
        return set()
    paths: set[str] = set()
    for java_file in sorted(controller_dir.rglob("*.java")):
        try:
            text = java_file.read_text(encoding="utf-8", errors="replace")
        except OSError as exc:
            LOGGER.warning("读取控制器失败 path=%s error=%s", java_file, exc)
            continue
        constants = dict(_JAVA_CONSTANT_PATTERN.findall(text))
        for match in _JAVA_MAPPING_PATTERN.finditer(text):
            resolved = _resolve_java_path(match.group(1), constants)
            if resolved:
                paths.add(resolved)
    return paths


def check_contract_consistency(
    contract_path: Path,
    controller_dir: Path,
) -> CheckResult:
    """检查契约路径与控制器映射是否一致。

    Args:
        contract_path: OpenAPI 契约路径。
        controller_dir: 控制器目录。

    Returns:
        :class:`CheckResult`。
    """
    contract_paths = extract_openapi_paths(contract_path)
    controller_paths = extract_controller_paths(controller_dir)
    if not contract_paths or not controller_paths:
        return CheckResult(
            "contract_lint",
            False,
            (f"契约路径={len(contract_paths)} 控制器路径={len(controller_paths)}，无法比对",),
        )
    missing_in_controller = sorted(
        path for path in contract_paths
        if not any(fragment in path for fragment in controller_paths)
        and path not in controller_paths
    )
    if missing_in_controller:
        preview = ", ".join(missing_in_controller[:5])
        return CheckResult(
            "contract_lint",
            False,
            (f"契约路径未在控制器中找到: {preview}",),
        )
    return CheckResult(
        "contract_lint",
        True,
        (f"契约 {len(contract_paths)} 条路径均在控制器中命中",),
    )


class SelfChecker:
    """草稿自检执行器。"""

    def check(
        self,
        draft_text: str,
        required_sections: Iterable[str],
        known_evidence_ids: Iterable[str],
        contract_result: CheckResult | None = None,
    ) -> CheckReport:
        """执行自检链。

        Args:
            draft_text: 草稿文本。
            required_sections: 必需章节标题。
            known_evidence_ids: 已知证据编号。
            contract_result: 可选的契约一致性检查结果。

        Returns:
            :class:`CheckReport`。
        """
        report = CheckReport()
        report.results.append(check_sections(draft_text, required_sections))
        report.results.append(check_citations(draft_text, known_evidence_ids))
        report.results.append(check_no_fabrication(draft_text))
        if contract_result is not None:
            report.results.append(contract_result)
        LOGGER.info("自检完成: passed=%s summary=%s", report.passed, report.summary())
        return report
