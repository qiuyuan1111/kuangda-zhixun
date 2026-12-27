"""EGCA Playbook 定义与草稿渲染。

每个 Playbook 对应一类缺口（Agent、需求分析、概要设计、详细设计、测试、部署、
一致性、工程收尾、结题汇编），采用模板方法固定“元信息—分节内容—证据引用—
人工确认事项”的结构，保证自检链可校验且不生成无证据的“通过”结论。
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from typing import Mapping

from gap_agent.coverage import PLAYBOOK_DEPENDENCIES
from gap_agent.models import EvidenceRef, GapItem

LOGGER = logging.getLogger(__name__)


@dataclass(frozen=True)
class PlaybookSpec:
    """Playbook 静态规格。

    Attributes:
        playbook_id: Playbook 标识。
        name: 中文名称。
        category: 对应缺口类别。
        sections: 必须出现的章节标题列表。
        outline: 各章节的草稿提示列表。
    """

    playbook_id: str
    name: str
    category: str
    sections: tuple[str, ...]
    outline: tuple[str, ...]


_PLAYBOOK_SPECS: tuple[PlaybookSpec, ...] = (
    PlaybookSpec(
        "PB-AGENT",
        "Agent 叙事补齐",
        "AGENT",
        ("要求与现状", "Agent 要素补齐", "证据引用", "待人工确认事项"),
        (
            "列出课程 Agent 要素要求与现有文档缺失点。",
            "按定位/感知—决策—行动/权限边界与人工复核/实现路径四段起草。",
            "引用仓库契约、代码与执行证据编号。",
            "标注需人工确认的事实与未闭环项。",
        ),
    ),
    PlaybookSpec(
        "PB-SA-OOA",
        "需求分析补齐",
        "SA_OOA",
        ("结构化分析补齐", "面向对象分析补齐", "证据引用", "待人工确认事项"),
        (
            "对照 DFD、数据字典、加工说明与 ERD 要求列出补齐点。",
            "对照用例图、用例规约、领域类图与活动图要求列出补齐点。",
            "引用现有设计文档与契约编号。",
            "标注需人工确认的术语与图表范围。",
        ),
    ),
    PlaybookSpec(
        "PB-ARCH",
        "概要设计补齐",
        "ARCH",
        ("概要设计补齐", "架构与质量属性", "证据引用", "待人工确认事项"),
        (
            "对照 SC、模块说明、耦合内聚与包图要求列出补齐点。",
            "对照设计类图、顺序图、设计原则、架构视图与质量属性要求列出补齐点。",
            "引用架构说明书与数据库设计包编号。",
            "标注需人工确认的架构取舍。",
        ),
    ),
    PlaybookSpec(
        "PB-DETAIL",
        "详细设计补齐",
        "DETAIL",
        ("详细设计补齐", "异常与降级", "证据引用", "待人工确认事项"),
        (
            "对照流程图/N-S/PAD、PDL、状态图、界面原型、复杂度与设计模式表列出补齐点。",
            "补充 Agent 调用失败、超时与降级的处理说明。",
            "引用代码事实与测试证据编号。",
            "标注需人工确认的算法与原型细节。",
        ),
    ),
    PlaybookSpec(
        "PB-TEST",
        "测试材料补齐",
        "TEST",
        ("测试计划", "测试用例与执行结果", "缺陷与结论", "证据引用", "待人工确认事项"),
        (
            "单列 Agent 测试安排与通过准则。",
            "整理用例编号、对应需求、输入、步骤、预期与实际结果。",
            "整理缺陷编号、严重级别、复现步骤与修复状态。",
            "引用测试证据与覆盖率报告编号。",
            "标注未执行项，禁止写成通过。",
        ),
    ),
    PlaybookSpec(
        "PB-DEPLOY",
        "部署材料补齐",
        "DEPLOY",
        ("部署环境与版本", "部署架构", "演示地址与运行说明", "证据引用", "待人工确认事项"),
        (
            "列出操作系统、运行时、数据库与中间件版本。",
            "给出组件、网络关系及 Agent 依赖的模型或工具服务。",
            "说明部署包或可访问演示地址与运行步骤。",
            "引用部署演练与配置模板证据编号。",
            "标注需人工确认的访问地址。",
        ),
    ),
    PlaybookSpec(
        "PB-CONSIST",
        "文档与代码一致性",
        "CONSIST",
        ("一致性差异", "修复建议", "证据引用", "待人工确认事项"),
        (
            "列出代码、契约、数据库包与文档的差异项。",
            "给出同步或增补建议。",
            "引用契约与迁移编号。",
            "标注需人工确认的冻结基线变更。",
        ),
    ),
    PlaybookSpec(
        "PB-CODE",
        "工程收尾",
        "CODE",
        ("工程收尾项", "证据引用", "待人工确认事项"),
        (
            "列出测试数据脚本、静态检查报告与演示脚本等收尾项。",
            "引用仓库与执行证据编号。",
            "标注外部阻塞项与责任人。",
        ),
    ),
    PlaybookSpec(
        "PB-REPORT",
        "结题汇编",
        "REPORT",
        ("课程要求对照", "结题汇编提纲", "证据引用", "待人工确认事项"),
        (
            "按课程要求章节列出覆盖与缺口。",
            "给出结题报告与过程模型报告的汇编提纲。",
            "引用各阶段文档与证据编号。",
            "标注需人工确认的结论。",
        ),
    ),
)


class BasePlaybook:
    """Playbook 抽象基类。"""

    def __init__(self, spec: PlaybookSpec) -> None:
        self.spec = spec

    @property
    def playbook_id(self) -> str:
        """返回 Playbook 标识。"""
        return self.spec.playbook_id

    def render(
        self,
        gap: GapItem,
        evidence_refs: list[EvidenceRef],
        context: Mapping[str, str] | None = None,
    ) -> str:
        """渲染缺口草稿。

        Args:
            gap: 缺口条目。
            evidence_refs: 可引用的证据列表。
            context: 可选上下文键值（如要求原文、代码事实摘要）。

        Returns:
            Markdown 草稿文本。
        """
        raise NotImplementedError


class TemplatePlaybook(BasePlaybook):
    """基于模板的确定性草稿生成器（无 LLM 时的默认实现）。"""

    def render(
        self,
        gap: GapItem,
        evidence_refs: list[EvidenceRef],
        context: Mapping[str, str] | None = None,
    ) -> str:
        """按 Playbook 规格渲染 Markdown 草稿。"""
        ctx = context or {}
        citations = self._citations(evidence_refs)
        lines: list[str] = [
            f"# {gap.title}",
            "",
            f"- 缺口编号: {gap.gap_id}",
            f"- 关联要求: {gap.rubric_ref}",
            f"- 缺口类别: {gap.category}",
            f"- Playbook: {self.playbook_id}",
            f"- 优先级: {gap.priority.value}",
            f"- 判定依据: {gap.rationale or '待补充'}",
            "",
        ]
        requirement = ctx.get("requirement", "")
        if requirement:
            lines.extend([f"要求原文: {requirement} {citations[0]}", ""])
        content_sections = [
            section for section in self.spec.sections if section not in ("证据引用", "待人工确认事项")
        ]
        for section, hint in zip(content_sections, self._section_hints()):
            lines.append(f"## {section}")
            lines.append(f"- {hint} {citations[0]}")
            lines.append(f"- 人工确认要点: {self._confirm_hint(section)} {citations[0]}")
            lines.append("")
        lines.append("## 证据引用")
        for citation in citations:
            lines.append(f"- 引用 {citation}")
        lines.append("")
        lines.append("## 待人工确认事项")
        lines.append(
            f"- 本稿由 EGCA 模板模式生成，所有结论需负责人确认后方可写入交付文档 {citations[0]}"
        )
        if gap.blocked_reason:
            lines.append(f"- 外部阻塞: {gap.blocked_reason} {citations[0]}")
        if gap.owner_action:
            lines.append(f"- 负责人动作: {gap.owner_action} {citations[0]}")
        lines.append("")
        return "\n".join(lines)

    def _section_hints(self) -> list[str]:
        """将 outline 与章节数对齐。"""
        hints = list(self.spec.outline)
        while len(hints) < len(self.spec.sections):
            hints.append("补充本节内容")
        return hints[: len(self.spec.sections)]

    def _confirm_hint(self, section: str) -> str:
        """返回章节的人工确认提示。"""
        return f"确认“{section}”中的事实、数字与未闭环项"

    def _citations(self, evidence_refs: list[EvidenceRef]) -> list[str]:
        """生成引用标记列表；无证据时使用待补充占位。"""
        if not evidence_refs:
            return ["[E:待补充]"]
        return [f"[E:{ref.ref_id}]" for ref in evidence_refs[:5]]


class PlaybookRegistry:
    """Playbook 注册表与路由。"""

    def __init__(self) -> None:
        self._playbooks: dict[str, TemplatePlaybook] = {
            spec.playbook_id: TemplatePlaybook(spec) for spec in _PLAYBOOK_SPECS
        }

    def get(self, playbook_id: str) -> TemplatePlaybook:
        """按标识获取 Playbook。

        Args:
            playbook_id: Playbook 标识。

        Returns:
            :class:`TemplatePlaybook` 实例。

        Raises:
            KeyError: Playbook 不存在时抛出。
        """
        if playbook_id not in self._playbooks:
            raise KeyError(f"Playbook 不存在: {playbook_id}")
        return self._playbooks[playbook_id]

    def list_ids(self) -> list[str]:
        """返回全部 Playbook 标识。"""
        return sorted(self._playbooks)

    def dependencies(self, playbook_id: str) -> tuple[str, ...]:
        """返回 Playbook 依赖。"""
        return PLAYBOOK_DEPENDENCIES.get(playbook_id, ())
