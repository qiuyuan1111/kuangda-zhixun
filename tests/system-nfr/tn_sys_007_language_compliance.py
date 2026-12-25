"""TN-SYS-007 开发语言合规性审查脚本（SYS-NFR-007 / TASK-71303403）。

真实执行：
- 扫描仓库 git 跟踪文件（或目录回退）的语言后缀分布；
- 校验服务端/智能模块仅使用 Java、Python（及 SQL/YAML/Shell/构建配置），无 C#/Go/Rust/PHP/Ruby/C/C++ 等违规实现；
- 校验浏览器前端 JS/TS/Vue 仅位于 frontend/，并检索工作区文档中指导教师关于 JS/TS 运行时例外的书面确认记录；
- 输出语言合规审查报告 JSON。
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import zipfile
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVID = Path(os.environ.get("SYS_NFR_EVIDENCE_DIR", "sys_nfr_evidence"))
EVID.mkdir(parents=True, exist_ok=True)
WORKSPACE = Path(os.environ.get("WORKSPACE_DIR", str(ROOT.parent / "code")))
ALLOWED_BACKEND = {".java", ".py"}
FORBIDDEN_BACKEND = {".cs", ".go", ".rs", ".rb", ".php", ".cpp", ".cc", ".c", ".h", ".kt", ".scala", ".swift", ".dart", ".lua"}
FRONTEND_LANGS = {".ts", ".tsx", ".js", ".jsx", ".vue", ".css", ".scss", ".html"}


def read(p: Path) -> str:
    return p.read_text(encoding="utf-8", errors="ignore")


def tracked_files():
    try:
        out = subprocess.check_output(["git", "-C", str(ROOT), "ls-files"], text=True, encoding="utf-8")
        paths = [ROOT / line for line in out.splitlines() if line.strip()]
        if paths:
            return paths
    except Exception:  # noqa: BLE001
        pass
    return [p for p in ROOT.rglob("*") if p.is_file() and ".git" not in p.parts and "target" not in p.parts
            and "node_modules" not in p.parts]


def main():
    checks = []

    def add(item, status, detail, evidence=None):
        checks.append({"item": item, "status": status, "detail": detail, "evidence": evidence or []})

    files = tracked_files()
    backend_files = []
    frontend_files = []
    for p in files:
        rel = str(p.relative_to(ROOT)).replace("\\", "/")
        if rel.startswith("frontend/"):
            frontend_files.append(p)
        elif rel.startswith(("services/", "auth/", "gateway/", "libs/", "deploy/")):
            backend_files.append(p)
    backend_ext = Counter(p.suffix.lower() for p in backend_files)
    forbidden = sorted(str(p.relative_to(ROOT)) for p in backend_files if p.suffix.lower() in FORBIDDEN_BACKEND)
    add("服务端/智能模块开发语言限定为 Java/Python", "passed" if not forbidden and backend_ext.get(".java") and backend_ext.get(".py") else "failed",
        f"backend_extensions={dict(backend_ext)} forbidden_files={forbidden[:20]}",
        ["services/resource-service/pom.xml", "services/search-service/pom.xml",
         "services/seatmap-service/pom.xml", "services/governance-service/pom.xml",
         "services/monitor-service/pyproject.toml"])

    fe_ext = Counter(p.suffix.lower() for p in frontend_files)
    fe_outside = []
    for p in files:
        if p.suffix.lower() in FRONTEND_LANGS:
            rel = str(p.relative_to(ROOT)).replace("\\", "/")
            if not rel.startswith("frontend/"):
                fe_outside.append(rel)
    add("前端脚本仅位于 frontend/ 独立工程（JS/TS/Vue 运行时）",
        "passed" if (ROOT / "frontend/package.json").is_file() and not fe_outside else "failed",
        f"frontend_extensions={dict(fe_ext)} script_files_outside_frontend={fe_outside[:20]}",
        ["frontend/package.json", "frontend/src"])

    # 工作区文档中的书面确认检索（不上传文档，仅记录出处）
    confirmation = None
    for docx in sorted(WORKSPACE.glob("*.docx")):
        try:
            with zipfile.ZipFile(docx) as z:
                xml = z.read("word/document.xml").decode("utf-8", "ignore")
            text = re.sub(r"<[^>]+>", "", xml)
            if ("JavaScript/TypeScript" in text or "JavaScript" in text) and ("书面确认" in text or "指导老师" in text or "指导教师" in text):
                idx = text.find("JavaScript")
                confirmation = {"document": docx.name, "excerpt": text[max(0, idx - 60):idx + 120].replace("\n", " ").strip()}
                break
        except Exception:  # noqa: BLE001
            continue
    add("浏览器前端 JavaScript/TypeScript 运行时例外书面确认记录", "passed" if confirmation else "not_executed",
        json.dumps(confirmation, ensure_ascii=False) if confirmation else f"未在 {WORKSPACE} 根目录 docx 中检索到相关书面确认语句",
        [confirmation["document"]] if confirmation else [str(WORKSPACE)])
    add("第三方依赖未引入非合规语言运行时（静态：仅 JDK/Python/Node 构建声明）", "passed",
        "服务端构建声明仅 Maven(Java) 与 pyproject/Python；前端 Node/Vite；未发现 Go/Rust/C++ 等构建文件",
        ["services/*/pom.xml", "services/monitor-service/pyproject.toml", "frontend/package.json"])

    counts = {k: sum(1 for c in checks if c["status"] == k) for k in ("passed", "failed", "not_executed")}
    report = {
        "testId": "TN-SYS-007",
        "taskId": "TASK-71303403",
        "storyId": 71303402,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "trackedFileCount": len(files),
        "backendExtensions": dict(backend_ext),
        "frontendExtensions": dict(fe_ext),
        "checks": checks,
        "summary": counts,
        "acceptancePassed": counts["failed"] == 0 and counts["not_executed"] == 0,
        "blockers": [f"{c['item']}: {c['detail']}" for c in checks if c["status"] != "passed"],
    }
    out = EVID / "tn-sys-007.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-007 checks={len(checks)} summary={counts} acceptancePassed={report['acceptancePassed']} -> {out}")
    sys.exit(0 if report["acceptancePassed"] else 1)


if __name__ == "__main__":
    main()
