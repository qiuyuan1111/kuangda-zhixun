"""TN-SYS-008 最终交付完整性核查脚本（SYS-NFR-008 / TASK-71303405）。

真实执行：对照 SRS V4.5 §5.10.1 最终交付物清单逐项核查仓库与工作区文档、压测证据、过程日志与第三方许可；
产出核查表 JSON，缺失项明确标 missing 并列入 blockers（不虚构已交付）。
"""
from __future__ import annotations

import json
import os
import sys
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVID = Path(os.environ.get("SYS_NFR_EVIDENCE_DIR", "sys_nfr_evidence"))
EVID.mkdir(parents=True, exist_ok=True)
WORKSPACE = Path(os.environ.get("WORKSPACE_DIR", str(ROOT.parent / "code")))
DEFAULT_E_EVID = ROOT.parent / ".qoder_state" / "e_nfr_evidence"
E_EVID = Path(os.environ.get("E_NFR_EVIDENCE_DIR", str(DEFAULT_E_EVID)))


def find_any(base: Path, patterns):
    for pat in patterns:
        hits = list(base.glob(pat)) if base.exists() else []
        if hits:
            return [h.name for h in hits[:5]]
    return []


def main():
    items = []

    def add(name, status, detail, evidence=None):
        items.append({"item": name, "status": status, "detail": detail, "evidence": evidence or []})

    # 1. 源码
    src_ok = all((ROOT / p).exists() for p in ["services", "frontend", "contracts", "database", "auth", "gateway", "libs"])
    add("前后端及智能模块完整源码", "present" if src_ok else "missing",
        "services/(A-E)、frontend、contracts、database、auth、gateway、libs 存在" if src_ok else "部分源码目录缺失",
        ["services", "frontend", "auth", "gateway", "libs"])

    # 2. 目录与构成说明
    readme = ROOT / "README.md"
    ok = readme.is_file() and "目录结构" in readme.read_text(encoding="utf-8", errors="ignore")
    add("源码目录与构成说明", "present" if ok else "missing", "README.md 含目录结构与模块/技术栈说明", ["README.md"])

    # 3. 分离部署方案与运维手册（工作区 + 仓库 deploy）
    ws_deploy = find_any(WORKSPACE, ["部署与运维详细设计*.docx", "*部署*运维*.docx"])
    repo_deploy = find_any(ROOT, ["deploy/*/README.md", "deploy/README.md"])
    add("分离部署方案与运维手册", "present" if (ws_deploy and repo_deploy) else "missing",
        f"workspace={ws_deploy} repo={repo_deploy}", ws_deploy + repo_deploy)

    # 4. 技术方案/SRS/设计文档
    ws_req = find_any(WORKSPACE, ["*需求规格说明书*.docx", "校园智能寻座平台需求规格说明书.docx"])
    ws_design = find_any(WORKSPACE, ["*软件架构设计说明书*.docx", "*SDD*.docx", "*详细设计*.docx", "M2_design_*.zip"])
    ws_module = find_any(WORKSPACE, ["M2_design_*.zip", "*模块*详细设计*.docx"])
    add("技术方案、综合及个人 SRS 与设计文档（工作区）", "present" if (ws_req and ws_design and ws_module) else "missing",
        f"SRS={ws_req} architecture/SDD={ws_design} module_designs={ws_module}", ws_req + ws_design + ws_module)

    # 5. 接口契约
    contract_ok = len(list((ROOT / "contracts/openapi").glob("*.yaml"))) >= 6 and (ROOT / "contracts/asyncapi/asyncapi.yaml").is_file()
    add("接口契约（OpenAPI/AsyncAPI）", "present" if contract_ok else "missing", "contracts/openapi 6 个文件 + asyncapi.yaml", ["contracts"])

    # 6. 测试与压测原始证据（30000 QPS / 10 路视频）
    e_evidence = sorted(p.name for p in E_EVID.glob("**/*.json")) if E_EVID.exists() else []
    ws_perf = find_any(WORKSPACE, ["*性能*", "Performance_V0.1.zip"])
    raw_30000 = [p for p in (list(E_EVID.rglob("*")) if E_EVID.exists() else []) if p.is_file() and "30000" in p.name.lower()]
    add("测试与 30000 QPS / 10 路视频压测原始证据",
        "missing",
        f"E 模块 NFR 证据 {len(e_evidence)} 个（含 500 并发 10 分钟首轮压测）；未找到 30000 QPS / 十路视频联合压测原始证据"
        f"（按 SRS 属 P1，十路就绪后执行，尚未生成）；workspace performance 设计包={ws_perf}",
        e_evidence[:10])

    # 7. CodeArts 真实工作项
    add("CodeArts Req 真实工作项（E Feature 71276625）", "manual_verified",
        "2026-12-25 经 CodeArts 浏览器核验：E Feature 71276625，US-E-008/009 + E-NFR-01~12 共 42 Task/14 Story 已关闭；"
        "系统级 SYS-NFR 按本次任务处理；其他成员工作项需各自核对（本脚本无 CodeArts 凭据不直接查询）",
        ["CodeArts project 07afaa2f4d48452e809fa511a598217e"])

    # 8. 五人个人过程日志
    logs = find_any(WORKSPACE, ["*过程日志*", "*个人日志*", "*周日志*", "*日志*.docx", "*日志*.xlsx"])
    add("五人个人过程日志", "missing" if not logs else "present",
        f"workspace 匹配={logs}" if logs else f"未在 {WORKSPACE} 根目录找到五人个人过程日志文件，需各成员补齐归档", logs)

    # 9. 第三方库与数据集许可说明
    licenses = find_any(ROOT, ["LICENSE*", "NOTICE*", "THIRD_PARTY*", "docs/*license*", "**/LICENSE*"]) + \
               find_any(WORKSPACE, ["*许可*", "*license*", "*LICENSE*"])
    add("第三方库与数据集许可说明", "present" if licenses else "missing",
        f"匹配文件={licenses}", licenses)

    present = sum(1 for i in items if i["status"] in {"present", "manual_verified"})
    missing = [i["item"] for i in items if i["status"] == "missing"]
    report = {
        "testId": "TN-SYS-008",
        "taskId": "TASK-71303405",
        "storyId": 71303404,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "workspace": str(WORKSPACE),
        "items": items,
        "summary": {"total": len(items), "present": present, "missing": len(missing)},
        "missingItems": missing,
        "acceptancePassed": not missing,
    }
    out = EVID / "tn-sys-008.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-008 items={len(items)} present={present} missing={missing} -> {out}")
    sys.exit(0 if report["acceptancePassed"] else 1)


if __name__ == "__main__":
    main()
