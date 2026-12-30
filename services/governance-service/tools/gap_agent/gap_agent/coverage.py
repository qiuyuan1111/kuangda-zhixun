"""课程要求覆盖矩阵、缺口识别与优先级排序。

根据扫描快照中的文档文本与证据文本，对课程要求条目逐条判定
``存在/部分/缺失/阻塞/不适用``，并映射到缺口类别、Playbook 与优先级。
依赖关系使用 Playbook 级 DAG，拓扑排序保证报告/测试类缺口依赖设计类缺口。
"""

from __future__ import annotations

import logging
from dataclasses import dataclass, field
from enum import Enum

from gap_agent.models import GapItem, GapStatus, Priority, RubricItem
from gap_agent.scanner import ScanSnapshot

LOGGER = logging.getLogger(__name__)

_DOMAIN_TERMS: tuple[str, ...] = (
    "Agent",
    "智能体",
    "数据流图",
    "DFD",
    "数据字典",
    "加工说明",
    "ERD",
    "用例图",
    "用例规约",
    "领域类图",
    "活动图",
    "SC",
    "结构图",
    "模块说明",
    "耦合",
    "内聚",
    "包图",
    "设计类图",
    "顺序图",
    "设计原则",
    "架构风格",
    "架构视图",
    "质量属性",
    "技术选型",
    "3NF",
    "关系模式",
    "流程图",
    "N-S",
    "PAD",
    "PDL",
    "伪代码",
    "异常",
    "超时",
    "降级",
    "状态图",
    "界面原型",
    "复杂度",
    "设计模式",
    "测试计划",
    "白盒",
    "黑盒",
    "测试用例",
    "缺陷",
    "测试报告",
    "部署",
    "演示地址",
    "编程规范",
    "数据库初始化",
    "测试数据",
    "可执行程序",
    "一致",
    "结业报告",
    "过程模型",
)

_CATEGORY_KEYWORDS: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("AGENT", ("Agent", "智能体")),
    ("REPORT", ("结业报告", "过程模型")),
    ("TEST", ("测试计划", "白盒", "黑盒", "测试用例", "缺陷", "测试报告", "覆盖率")),
    ("DETAIL", ("流程图", "N-S", "PAD", "PDL", "伪代码", "设计模式", "复杂度",
                "界面原型", "状态图", "顺序图", "降级")),
    ("DEPLOY", ("部署", "演示地址")),
    ("CONSIST", ("文档与系统一致", "一致")),
    ("CODE", ("编程规范", "数据库初始化", "测试数据", "可执行程序")),
    ("ARCH", ("SC", "结构图", "包图", "设计类图", "设计原则", "架构风格",
              "架构视图", "质量属性", "技术选型", "数据库设计", "ERD")),
    ("SA_OOA", ("数据流图", "DFD", "数据字典", "加工说明", "用例图", "用例规约",
                "领域类图", "活动图")),
)

_CATEGORY_PLAYBOOK: dict[str, str] = {
    "AGENT": "PB-AGENT",
    "SA_OOA": "PB-SA-OOA",
    "ARCH": "PB-ARCH",
    "DETAIL": "PB-DETAIL",
    "TEST": "PB-TEST",
    "DEPLOY": "PB-DEPLOY",
    "CONSIST": "PB-CONSIST",
    "CODE": "PB-CODE",
    "REPORT": "PB-REPORT",
}

PLAYBOOK_DEPENDENCIES: dict[str, tuple[str, ...]] = {
    "PB-AGENT": (),
    "PB-SA-OOA": ("PB-AGENT",),
    "PB-ARCH": ("PB-SA-OOA",),
    "PB-DETAIL": ("PB-ARCH",),
    "PB-TEST": ("PB-DETAIL",),
    "PB-DEPLOY": ("PB-CONSIST",),
    "PB-CONSIST": (),
    "PB-CODE": (),
    "PB-REPORT": ("PB-TEST", "PB-DEPLOY", "PB-CONSIST"),
}

_P0_CATEGORIES = {"AGENT", "DETAIL", "TEST", "REPORT"}
_P1_CATEGORIES = {"ARCH", "SA_OOA", "DEPLOY", "CONSIST", "CODE"}


class CoverageStatus(str, Enum):
    """课程要求覆盖判定结果。"""

    PRESENT = "PRESENT"
    PARTIAL = "PARTIAL"
    MISSING = "MISSING"
    BLOCKED = "BLOCKED"
    SKIPPED = "SKIPPED"


@dataclass(frozen=True)
class CoverageEntry:
    """一条课程要求的覆盖判定。

    Attributes:
        rubric_item: 课程要求条目。
        category: 缺口类别。
        status: 覆盖状态。
        matched_terms: 在文档语料中命中的术语。
        missing_terms: 未命中的术语。
        rationale: 判定说明。
    """

    rubric_item: RubricItem
    category: str
    status: CoverageStatus
    matched_terms: tuple[str, ...] = ()
    missing_terms: tuple[str, ...] = ()
    rationale: str = ""


@dataclass
class CoverageReport:
    """覆盖矩阵汇总。

    Attributes:
        entries: 覆盖条目列表。
        gaps: 生成的缺口列表。
    """

    entries: list[CoverageEntry] = field(default_factory=list)
    gaps: list[GapItem] = field(default_factory=list)

    def summary(self) -> dict[str, int]:
        """按状态汇总条目数。"""
        counts: dict[str, int] = {}
        for entry in self.entries:
            key = entry.status.value
            counts[key] = counts.get(key, 0) + 1
        return counts


def classify_category(text: str) -> str:
    """根据要求文本判定缺口类别。

    Args:
        text: 课程要求文本。

    Returns:
        类别编码；无法判定时返回 ``REPORT``。
    """
    for category, keywords in _CATEGORY_KEYWORDS:
        if any(keyword in text for keyword in keywords):
            return category
    return "REPORT"


def required_terms(text: str) -> list[str]:
    """抽取要求文本中的领域术语。

    Args:
        text: 课程要求文本。

    Returns:
        命中的术语列表（保持定义顺序并去重）。
    """
    found: list[str] = []
    for term in _DOMAIN_TERMS:
        if term in text and term not in found:
            found.append(term)
    return found


def evaluate_requirement(
    item: RubricItem,
    corpus_text: str,
    evidence_text: str,
) -> CoverageEntry:
    """判定单条课程要求的覆盖状态。

    Args:
        item: 课程要求条目。
        corpus_text: 工作区文档合并文本。
        evidence_text: 执行证据合并文本。

    Returns:
        :class:`CoverageEntry`。
    """
    terms = required_terms(item.text)
    if not terms:
        return CoverageEntry(item, classify_category(item.text), CoverageStatus.SKIPPED)
    category = classify_category(item.text)
    corpus_lower = corpus_text.lower()
    matched = tuple(term for term in terms if term.lower() in corpus_lower)
    missing = tuple(term for term in terms if term not in matched)
    if item.text and "演示地址" in item.text and "部署包" in item.text:
        status = CoverageStatus.BLOCKED
        rationale = "需要可访问的演示地址或部署包确认，属外部/部署环境输入"
        return CoverageEntry(item, category, status, matched, missing, rationale)
    if not matched:
        status = CoverageStatus.MISSING
        rationale = f"文档语料未命中任何术语: {', '.join(terms)}"
    elif missing:
        status = CoverageStatus.PARTIAL
        rationale = f"命中 {len(matched)}/{len(terms)} 个术语，缺少: {', '.join(missing)}"
    else:
        status = CoverageStatus.PRESENT
        rationale = f"全部术语命中: {', '.join(terms)}"
    if evidence_text and any(term.lower() in evidence_text.lower() for term in matched):
        rationale = f"{rationale}；执行证据中亦有命中"
    return CoverageEntry(item, category, status, matched, missing, rationale)


def build_coverage(
    items: list[RubricItem],
    snapshot: ScanSnapshot,
) -> CoverageReport:
    """构建覆盖矩阵并生成缺口台账条目。

    Args:
        items: 课程要求条目列表。
        snapshot: 感知扫描快照。

    Returns:
        :class:`CoverageReport`。
    """
    corpus_text = snapshot.corpus_text()
    evidence_text = "\n".join(ref.path for ref in snapshot.evidence_refs)
    report = CoverageReport()
    counter = 0
    for item in items:
        entry = evaluate_requirement(item, corpus_text, evidence_text)
        report.entries.append(entry)
        if entry.status in (CoverageStatus.PRESENT, CoverageStatus.SKIPPED):
            continue
        counter += 1
        playbook = _CATEGORY_PLAYBOOK.get(entry.category, "PB-REPORT")
        status = GapStatus.NEW
        blocked_reason = ""
        if entry.status is CoverageStatus.BLOCKED:
            status = GapStatus.BLOCKED
            blocked_reason = entry.rationale
        priority = assign_priority(entry)
        gap = GapItem(
            gap_id=f"G-{counter:04d}",
            rubric_ref=item.item_id,
            category=entry.category,
            title=_gap_title(item, entry),
            status=status,
            priority=priority,
            playbook=playbook,
            rationale=entry.rationale,
            blocked_reason=blocked_reason,
        )
        report.gaps.append(gap)
    LOGGER.info("覆盖矩阵完成: entries=%d gaps=%d", len(report.entries), len(report.gaps))
    return report


def _gap_title(item: RubricItem, entry: CoverageEntry) -> str:
    """根据课程要求生成缺口标题。"""
    snippet = item.text if len(item.text) <= 48 else f"{item.text[:48]}…"
    return f"[{entry.category}] {snippet}"


def assign_priority(entry: CoverageEntry) -> Priority:
    """根据覆盖结果与类别分配优先级。

    Args:
        entry: 覆盖条目。

    Returns:
        :class:`Priority`。
    """
    if entry.status is CoverageStatus.BLOCKED:
        return Priority.P2
    if entry.category in _P0_CATEGORIES:
        return Priority.P0
    if entry.category in _P1_CATEGORIES:
        return Priority.P1
    return Priority.P2


_PLAYBOOK_ORDER: dict[str, int] = {
    "PB-AGENT": 0,
    "PB-SA-OOA": 1,
    "PB-ARCH": 2,
    "PB-DETAIL": 3,
    "PB-CONSIST": 4,
    "PB-CODE": 5,
    "PB-DEPLOY": 6,
    "PB-TEST": 7,
    "PB-REPORT": 8,
}


def topological_order(gaps: list[GapItem]) -> list[GapItem]:
    """按 Playbook 依赖与优先级对缺口排序。

    Args:
        gaps: 缺口列表。

    Returns:
        拓扑排序后的缺口列表；阻塞项保留在末尾。
    """
    active = [gap for gap in gaps if gap.status is not GapStatus.BLOCKED]
    blocked = [gap for gap in gaps if gap.status is GapStatus.BLOCKED]
    playbooks = {gap.playbook for gap in active}
    ordered: list[GapItem] = []
    remaining = sorted(
        active,
        key=lambda g: (g.priority.value, _PLAYBOOK_ORDER.get(g.playbook, 99), g.gap_id),
    )
    resolved: set[str] = set()
    while remaining:
        progressed = False
        for gap in list(remaining):
            deps = PLAYBOOK_DEPENDENCIES.get(gap.playbook, ())
            unmet = [dep for dep in deps if dep in playbooks and dep not in resolved]
            if unmet:
                continue
            ordered.append(gap)
            remaining.remove(gap)
            resolved.add(gap.playbook)
            progressed = True
        if not progressed:
            ordered.extend(remaining)
            break
    ordered.extend(sorted(blocked, key=lambda g: g.gap_id))
    return ordered
