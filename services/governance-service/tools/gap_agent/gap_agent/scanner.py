"""工作区文档、代码仓库与证据目录扫描。

扫描结果统一表示为 :class:`ScanSnapshot`：文档与证据转换为
:class:`EvidenceRef`（带 SHA-256），文本内容进入 ``doc_texts`` 供覆盖矩阵
与自检使用，仓库事实（分支、提交、契约、迁移与测试数量）进入 ``repo_facts``。
"""

from __future__ import annotations

import hashlib
import logging
import re
import subprocess
import zipfile
from dataclasses import dataclass, field
from pathlib import Path
from xml.etree import ElementTree

from gap_agent.models import EvidenceKind, EvidenceRef, utc_now_iso

LOGGER = logging.getLogger(__name__)

_W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
_TEXT_SUFFIXES = {".md", ".txt", ".csv", ".json"}
_DOC_SUFFIXES = {".docx", ".zip", ".pdf"}
_SKIP_DIRS = {
    ".git",
    "node_modules",
    "target",
    "__pycache__",
    ".run",
    ".pytest_cache",
    ".qoder_worktrees",
}
_MAX_TEXT_BYTES = 2 * 1024 * 1024
_MAX_EVIDENCE_BYTES = 2 * 1024 * 1024


@dataclass(frozen=True)
class RepoFacts:
    """仓库扫描事实。

    Attributes:
        branch: 当前分支。
        head: 当前提交短 SHA。
        dirty: 是否存在未提交改动。
        contract_paths: 契约文件相对路径列表。
        migration_count: governance 迁移数量。
        test_file_count: 治理服务测试文件数量。
        source_file_count: 治理服务主代码文件数量。
    """

    branch: str = ""
    head: str = ""
    dirty: bool = False
    contract_paths: tuple[str, ...] = ()
    migration_count: int = 0
    test_file_count: int = 0
    source_file_count: int = 0


@dataclass(frozen=True)
class CodeFacts:
    """治理服务代码事实摘要，供详细设计类草稿引用。

    Attributes:
        classes: 主代码中的类名列表。
        public_method_count: 公共方法数量。
        endpoint_count: 控制器映射路径数量。
        migrations: 迁移文件名列表。
        test_file_count: 测试文件数量。
    """

    classes: tuple[str, ...] = ()
    public_method_count: int = 0
    endpoint_count: int = 0
    migrations: tuple[str, ...] = ()
    test_file_count: int = 0


_CLASS_PATTERN = re.compile(r"\b(?:class|interface|enum|record)\s+([A-Z]\w*)")
_PUBLIC_METHOD_PATTERN = re.compile(r"\bpublic\s+[\w<>\[\], ?]+\s+\w+\s*\(")
_ENDPOINT_PATTERN = re.compile(
    r"@(?:Get|Post|Put|Delete|Patch)Mapping\(\s*(?:path\s*=\s*)?([^,\)]+)"
)


@dataclass
class ScanSnapshot:
    """一次感知阶段得到的扫描快照。

    Attributes:
        workspace_refs: 工作区文档证据引用。
        evidence_refs: 执行证据引用。
        doc_texts: 文档路径到抽取文本的映射。
        repo_facts: 仓库事实。
        scanned_at: 扫描时间。
    """

    workspace_refs: list[EvidenceRef] = field(default_factory=list)
    evidence_refs: list[EvidenceRef] = field(default_factory=list)
    doc_texts: dict[str, str] = field(default_factory=dict)
    repo_facts: RepoFacts = field(default_factory=RepoFacts)
    scanned_at: str = field(default_factory=utc_now_iso)

    def all_refs(self) -> list[EvidenceRef]:
        """返回工作区与执行证据的全部引用。"""
        return [*self.workspace_refs, *self.evidence_refs]

    def corpus_text(self) -> str:
        """返回用于关键词匹配的合并文本。"""
        parts = [self.doc_texts[key] for key in sorted(self.doc_texts)]
        return "\n".join(parts)


def sha256_file(path: Path) -> str:
    """计算文件 SHA-256。

    Args:
        path: 文件路径。

    Returns:
        十六进制摘要字符串；读取失败时返回空字符串。
    """
    digest = hashlib.sha256()
    try:
        with path.open("rb") as handle:
            for chunk in iter(lambda: handle.read(65536), b""):
                digest.update(chunk)
    except OSError as exc:
        LOGGER.warning("计算文件摘要失败 path=%s error=%s", path, exc)
        return ""
    return digest.hexdigest()


def extract_docx_text(path: Path) -> str:
    """抽取 docx 段落文本。

    Args:
        path: docx 路径。

    Returns:
        段落文本以换行拼接；失败时返回空字符串。
    """
    try:
        with zipfile.ZipFile(path) as archive:
            xml_bytes = archive.read("word/document.xml")
        root = ElementTree.fromstring(xml_bytes)
    except (OSError, zipfile.BadZipFile, KeyError, ElementTree.ParseError) as exc:
        LOGGER.warning("抽取 docx 文本失败 path=%s error=%s", path, exc)
        return ""
    lines: list[str] = []
    for paragraph in root.iter(f"{{{_W_NS}}}p"):
        text = "".join(node.text or "" for node in paragraph.iter(f"{{{_W_NS}}}t")).strip()
        if text:
            lines.append(text)
    return "\n".join(lines)


def _iter_files(root: Path, suffixes: set[str], limit: int) -> list[Path]:
    """按后缀递归收集文件并限制数量。"""
    if not root.exists():
        return []
    collected: list[Path] = []
    for path in sorted(root.rglob("*")):
        if len(collected) >= limit:
            break
        if not path.is_file():
            continue
        if any(part in _SKIP_DIRS for part in path.parts):
            continue
        if path.suffix.lower() not in suffixes:
            continue
        collected.append(path)
    return collected


def scan_workspace_docs(
    workspace_root: Path, limit: int = 200
) -> tuple[list[EvidenceRef], dict[str, str]]:
    """扫描工作区文档并抽取可读文本。

    Args:
        workspace_root: 工作区根目录。
        limit: 最多扫描文件数。

    Returns:
        证据引用列表与文本映射。
    """
    refs: list[EvidenceRef] = []
    texts: dict[str, str] = {}
    now = utc_now_iso()
    for index, path in enumerate(_iter_files(workspace_root, _TEXT_SUFFIXES | _DOC_SUFFIXES,
                                              limit), start=1):
        suffix = path.suffix.lower()
        ref_id = f"W-{index:04d}"
        try:
            rel = str(path.relative_to(workspace_root))
        except ValueError:
            rel = str(path)
        kind = EvidenceKind.DOC
        refs.append(
            EvidenceRef(
                ref_id=ref_id,
                path=rel,
                sha256=sha256_file(path),
                kind=kind,
                captured_at=now,
                source_run="workspace_scan",
            )
        )
        if suffix == ".docx":
            text = extract_docx_text(path)
            if text:
                texts[rel] = text
        elif suffix in _TEXT_SUFFIXES:
            try:
                if path.stat().st_size <= _MAX_TEXT_BYTES:
                    texts[rel] = path.read_text(encoding="utf-8", errors="replace")
            except OSError as exc:
                LOGGER.warning("读取文本失败 path=%s error=%s", path, exc)
    return refs, texts


def scan_evidence(evidence_root: Path, limit: int = 200) -> list[EvidenceRef]:
    """扫描执行证据目录（JSON 为主）。

    Args:
        evidence_root: 证据根目录。
        limit: 最多扫描文件数。

    Returns:
        证据引用列表。
    """
    refs: list[EvidenceRef] = []
    now = utc_now_iso()
    for index, path in enumerate(_iter_files(evidence_root, {".json"}, limit), start=1):
        try:
            rel = str(path.relative_to(evidence_root))
        except ValueError:
            rel = str(path)
        refs.append(
            EvidenceRef(
                ref_id=f"E-{index:04d}",
                path=rel,
                sha256=sha256_file(path),
                kind=EvidenceKind.EVIDENCE,
                captured_at=now,
                source_run="evidence_scan",
            )
        )
    return refs


def _git_output(repo_root: Path, args: list[str]) -> str:
    """执行 git 命令并返回标准输出，失败时返回空字符串。"""
    try:
        completed = subprocess.run(
            ["git", *args],
            cwd=repo_root,
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        LOGGER.warning("git 命令失败 args=%s error=%s", args, exc)
        return ""
    if completed.returncode != 0:
        return ""
    return completed.stdout.strip()


def scan_repo(repo_root: Path) -> RepoFacts:
    """扫描代码仓库事实。

    Args:
        repo_root: 仓库根目录。

    Returns:
        :class:`RepoFacts`。
    """
    if not repo_root.exists():
        return RepoFacts()
    branch = _git_output(repo_root, ["branch", "--show-current"])
    head = _git_output(repo_root, ["rev-parse", "--short", "HEAD"])
    dirty = bool(_git_output(repo_root, ["status", "--porcelain"]))
    contracts_dir = repo_root / "contracts" / "openapi"
    contract_paths: list[str] = []
    if contracts_dir.exists():
        contract_paths = sorted(str(p.relative_to(repo_root)) for p in contracts_dir.glob("*.yaml"))
    governance_dir = repo_root / "database" / "governance" / "migration"
    migration_count = len(list(governance_dir.glob("*.sql"))) if governance_dir.exists() else 0
    service_dir = repo_root / "services" / "governance-service"
    test_dir = service_dir / "src" / "test"
    main_dir = service_dir / "src" / "main"
    test_count = len(list(test_dir.rglob("*.java"))) if test_dir.exists() else 0
    source_count = len(list(main_dir.rglob("*.java"))) if main_dir.exists() else 0
    return RepoFacts(
        branch=branch,
        head=head,
        dirty=dirty,
        contract_paths=tuple(contract_paths),
        migration_count=migration_count,
        test_file_count=test_count,
        source_file_count=source_count,
    )


def extract_code_facts(repo_root: Path) -> CodeFacts:
    """抽取治理服务主代码与迁移事实。

    Args:
        repo_root: 仓库根目录。

    Returns:
        :class:`CodeFacts`；目录不存在时返回空事实。
    """
    main_dir = repo_root / "services" / "governance-service" / "src" / "main" / "java"
    classes: set[str] = set()
    public_methods = 0
    endpoints = 0
    if main_dir.exists():
        for java_file in sorted(main_dir.rglob("*.java")):
            try:
                text = java_file.read_text(encoding="utf-8", errors="replace")
            except OSError as exc:
                LOGGER.warning("读取主代码失败 path=%s error=%s", java_file, exc)
                continue
            classes.update(_CLASS_PATTERN.findall(text))
            public_methods += len(_PUBLIC_METHOD_PATTERN.findall(text))
            endpoints += len(_ENDPOINT_PATTERN.findall(text))
    migration_dir = repo_root / "database" / "governance" / "migration"
    migrations = (
        tuple(sorted(path.name for path in migration_dir.glob("*.sql")))
        if migration_dir.exists()
        else ()
    )
    test_dir = repo_root / "services" / "governance-service" / "src" / "test"
    test_files = len(list(test_dir.rglob("*.java"))) if test_dir.exists() else 0
    return CodeFacts(
        classes=tuple(sorted(classes)),
        public_method_count=public_methods,
        endpoint_count=endpoints,
        migrations=migrations,
        test_file_count=test_files,
    )


def build_snapshot(
    workspace_root: Path,
    repo_root: Path,
    evidence_root: Path,
    doc_limit: int = 200,
) -> ScanSnapshot:
    """执行完整感知扫描。

    Args:
        workspace_root: 工作区文档目录。
        repo_root: 代码仓库目录。
        evidence_root: 证据目录。
        doc_limit: 文档扫描上限。

    Returns:
        :class:`ScanSnapshot`。
    """
    workspace_refs, doc_texts = scan_workspace_docs(workspace_root, doc_limit)
    evidence_refs = scan_evidence(evidence_root, doc_limit)
    repo_facts = scan_repo(repo_root)
    LOGGER.info(
        "扫描完成: docs=%d evidence=%d branch=%s head=%s",
        len(workspace_refs),
        len(evidence_refs),
        repo_facts.branch,
        repo_facts.head,
    )
    return ScanSnapshot(
        workspace_refs=workspace_refs,
        evidence_refs=evidence_refs,
        doc_texts=doc_texts,
        repo_facts=repo_facts,
    )
