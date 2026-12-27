"""课程要求解析测试。"""

from __future__ import annotations

from pathlib import Path
from typing import Callable

from gap_agent.rubric import parse_rubric_docx, parse_rubric_text


def test_parse_rubric_text_tracks_sections() -> None:
    text = "\n".join(
        [
            "一、目的",
            "完成系统软件工程项目并形成文档",
            "五、Agent（智能体）要素要求",
            "须具备可辨识的感知输入、决策逻辑与行动输出",
        ]
    )
    items = parse_rubric_text(text)
    assert [item.item_id for item in items] == ["R-001", "R-002"]
    assert items[0].section == "一、目的"
    assert items[1].section == "五、Agent（智能体）要素要求"
    assert "感知输入" in items[1].text


def test_parse_rubric_text_skips_short_lines() -> None:
    items = parse_rubric_text("目录\n一\n这是有效的一条要求内容")
    assert len(items) == 1
    assert items[0].text == "这是有效的一条要求内容"


def test_parse_rubric_docx_reads_paragraphs(
    docx_factory: Callable[[str, list[str]], Path]
) -> None:
    path = docx_factory(
        "rubric.docx",
        ["五、Agent（智能体）要素要求", "须明确智能体的权限边界与人工复核机制"],
    )
    items = parse_rubric_docx(path)
    assert len(items) == 1
    assert items[0].section == "五、Agent（智能体）要素要求"
    assert "人工复核机制" in items[0].text


def test_parse_rubric_docx_missing_file_returns_empty(tmp_path: Path) -> None:
    assert parse_rubric_docx(tmp_path / "missing.docx") == []
