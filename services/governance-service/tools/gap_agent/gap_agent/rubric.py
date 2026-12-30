"""课程结业报告要求文档（docx）解析。

将要求 docx 的段落文本转换为可检查的 :class:`RubricItem` 列表，
保留所属章节标题，供覆盖矩阵与自检使用。
"""

from __future__ import annotations

import logging
import re
import zipfile
from pathlib import Path
from xml.etree import ElementTree

from gap_agent.models import RubricItem

LOGGER = logging.getLogger(__name__)

_W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
_SECTION_PATTERN = re.compile(r"^[一二三四五六七八九十]+、")
_SUBSECTION_PATTERN = re.compile(r"^\d+(\.\d+)*\s*")
_MIN_TEXT_LENGTH = 4


def _paragraph_texts(docx_path: Path) -> list[str]:
    """读取 docx 文档的全部段落文本。

    Args:
        docx_path: docx 文件路径。

    Returns:
        段落文本列表，空段落已剔除。

    Raises:
        FileNotFoundError: 文件不存在时抛出。
        zipfile.BadZipFile: 文件不是合法 docx 时抛出。
    """
    if not docx_path.exists():
        raise FileNotFoundError(f"课程要求文档不存在: {docx_path}")
    with zipfile.ZipFile(docx_path) as archive:
        xml_bytes = archive.read("word/document.xml")
    root = ElementTree.fromstring(xml_bytes)
    paragraphs: list[str] = []
    for paragraph in root.iter(f"{{{_W_NS}}}p"):
        parts = [node.text or "" for node in paragraph.iter(f"{{{_W_NS}}}t")]
        text = "".join(parts).strip()
        if text:
            paragraphs.append(text)
    return paragraphs


def parse_rubric_lines(lines: list[str]) -> list[RubricItem]:
    """将段落文本列表解析为课程要求条目。

    Args:
        lines: 已按文档顺序排列的段落文本列表。

    Returns:
        :class:`RubricItem` 列表，章节标题不会单独成为条目。
    """
    items: list[RubricItem] = []
    current_section = "总则"
    counter = 0
    for raw in lines:
        text = raw.strip()
        if len(text) < _MIN_TEXT_LENGTH:
            continue
        if _SECTION_PATTERN.match(text):
            current_section = text
            continue
        if _SUBSECTION_PATTERN.match(text) and len(text) <= 20:
            current_section = text
            continue
        if text == "目录":
            continue
        counter += 1
        items.append(
            RubricItem(
                item_id=f"R-{counter:03d}",
                section=current_section,
                text=text,
                mandatory=True,
            )
        )
    return items


def parse_rubric_docx(docx_path: Path) -> list[RubricItem]:
    """解析课程结业报告要求 docx 文件。

    Args:
        docx_path: 课程要求 docx 路径。

    Returns:
        课程要求条目列表。
    """
    try:
        lines = _paragraph_texts(docx_path)
    except (FileNotFoundError, zipfile.BadZipFile, KeyError, ElementTree.ParseError) as exc:
        LOGGER.warning("解析课程要求文档失败，返回空清单: %s", exc)
        return []
    items = parse_rubric_lines(lines)
    LOGGER.info("课程要求解析完成: %d 条", len(items))
    return items


def parse_rubric_text(text: str) -> list[RubricItem]:
    """从纯文本解析课程要求条目，便于测试与离线回放。

    Args:
        text: 多行文本。

    Returns:
        课程要求条目列表。
    """
    return parse_rubric_lines(text.splitlines())
