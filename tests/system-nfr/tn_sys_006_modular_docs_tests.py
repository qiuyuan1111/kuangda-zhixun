"""TN-SYS-006 模块化源码与文档验收审查脚本（SYS-NFR-06 / TASK-71303401）。

真实执行：
- 审查五大业务子系统目录边界、README/依赖声明/源码/测试目录；
- 核查契约文档、配置模板、数据库迁移与根 README 目录说明；
- 可选执行各模块自动化单元测试（SYS_NFR_RUN_UNIT_TESTS=1 时执行 Maven/pytest 并解析真实结果）；
- 未执行项如实记录，不伪造通过。

环境变量：SYS_NFR_EVIDENCE_DIR、SYS_NFR_RUN_UNIT_TESTS=1、JAVA_HOME/MAVEN_REPO_LOCAL/B_PYTHON
"""
from __future__ import annotations

import glob
import json
import os
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVID = Path(os.environ.get("SYS_NFR_EVIDENCE_DIR", "sys_nfr_evidence"))
EVID.mkdir(parents=True, exist_ok=True)
SERVICES = ["resource-service", "monitor-service", "search-service", "seatmap-service", "governance-service"]


def main():
    checks = []

    def add(item, status, detail, evidence=None):
        checks.append({"item": item, "status": status, "detail": detail, "evidence": evidence or []})

    # 1. 五服务目录/文档/测试结构
    svc_detail = {}
    all_ok = True
    for svc in SERVICES:
        base = ROOT / "services" / svc
        info = {
            "readme": (base / "README.md").is_file(),
            "build_file": (base / "pom.xml").is_file() or (base / "pyproject.toml").is_file(),
            "main_src": (base / "src/main").is_dir() or (base / "monitor").is_dir(),
            "tests": (base / "src/test").is_dir() or (base / "tests").is_dir(),
        }
        info["ok"] = all(info.values())
        all_ok = all_ok and info["ok"]
        svc_detail[svc] = info
    add("五大子系统独立目录/README/构建声明/源码/测试完备", "passed" if all_ok else "failed",
        json.dumps(svc_detail, ensure_ascii=False),
        [f"services/{s}/README.md" for s in SERVICES])

    # 2. 契约/配置/根文档
    docs_ok = (ROOT / "README.md").is_file() and (ROOT / "AGENTS.md").is_file() and \
              (ROOT / "contracts/openapi/campus-openapi.yaml").is_file() and \
              (ROOT / "contracts/asyncapi/asyncapi.yaml").is_file() and (ROOT / ".env.example").is_file()
    add("根 README/AGENTS/总契约/.env.example 配置模板完备", "passed" if docs_ok else "failed",
        f"README={(ROOT / 'README.md').is_file()} AGENTS={(ROOT / 'AGENTS.md').is_file()} "
        f"campus-openapi={(ROOT / 'contracts/openapi/campus-openapi.yaml').is_file()} "
        f"asyncapi={(ROOT / 'contracts/asyncapi/asyncapi.yaml').is_file()} env_example={(ROOT / '.env.example').is_file()}",
        ["README.md", "AGENTS.md", ".env.example"])

    db_migrations = sorted((ROOT / "database").rglob("migration/*.sql"))
    add("数据库迁移按模块独立组织", "passed" if len(db_migrations) >= 20 else "failed",
        f"migration_sql_files={len(db_migrations)}",
        [str(p.parent.relative_to(ROOT)) for p in db_migrations[:5]])

    # 3. 自动化测试盘点
    inventory = {}
    for svc in SERVICES:
        files = [p for p in (ROOT / "services" / svc).rglob("*")
                 if p.is_file() and any("test" in part for part in p.parts) and p.suffix in {".java", ".py"}]
        inventory[svc] = len(files)
    add("自动化单元/回归测试用例文件存在", "passed" if all(v > 0 for v in inventory.values()) else "failed",
        json.dumps(inventory, ensure_ascii=False), ["services/*/src/test", "services/monitor-service/tests"])

    # 4. 可选真实执行单元测试
    run_tests = os.environ.get("SYS_NFR_RUN_UNIT_TESTS", "0") == "1"
    if run_tests:
        java_home = os.environ.get("SYS_NFR_JAVA_HOME") or os.environ.get("JAVA_HOME") or ""
        if not java_home:
            cand = ROOT / ".run" / "jdk-21"
            java_home = str(cand) if cand.exists() else ""
        if not java_home:
            add("五大模块单元/回归测试真实执行", "not_executed",
                "未设置 JAVA_HOME/SYS_NFR_JAVA_HOME，且仓库内无 .run/jdk-21，无法执行 Maven/真实模块回归",
                ["mvn test", "pytest -q"])
        else:
            env = os.environ.copy()
            env["JAVA_HOME"] = java_home
            env["PATH"] = str(Path(java_home) / "bin") + os.pathsep + env.get("PATH", "")
            repo_local = os.environ.get("MAVEN_REPO_LOCAL", str(ROOT / ".run/m2/repository"))
            results = {}
            mvn_cmd = shutil.which("mvn.cmd") or shutil.which("mvn")
            for svc in ["resource-service", "search-service", "seatmap-service", "governance-service"]:
                if not mvn_cmd:
                    results[svc] = {"exit": -1, "error": "mvn not found"}
                    continue
                cmd = [mvn_cmd, "-B", "-ntp", f"-Dmaven.repo.local={repo_local}", "-f", str(ROOT / "services" / svc / "pom.xml"), "test"]
                try:
                    r = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=420, cwd=ROOT)
                    reports = list((ROOT / "services" / svc / "target/surefire-reports").glob("TEST-*.xml"))
                    t = f = e = s = 0
                    for rp in reports:
                        root = ET.parse(rp).getroot()
                        t += int(root.attrib.get("tests", 0)); f += int(root.attrib.get("failures", 0))
                        e += int(root.attrib.get("errors", 0)); s += int(root.attrib.get("skipped", 0))
                    results[svc] = {"exit": r.returncode, "tests": t, "failures": f, "errors": e, "skipped": s}
                except Exception as exc:  # noqa: BLE001
                    results[svc] = {"exit": -1, "error": str(exc)}
            b_py = os.environ.get("B_PYTHON") or sys.executable
            if not Path(b_py).exists():
                b_py = sys.executable
            try:
                r = subprocess.run([b_py, "-m", "pytest", "-q"], cwd=ROOT / "services/monitor-service",
                                   capture_output=True, text=True, timeout=420)
                tail = (r.stdout or "").strip().splitlines()[-1] if (r.stdout or "").strip() else ""
                results["monitor-service"] = {"exit": r.returncode, "summary": tail}
            except Exception as exc:  # noqa: BLE001
                results["monitor-service"] = {"exit": -1, "error": str(exc)}
            ok = all(v.get("exit") == 0 for v in results.values())
            add("五大模块单元/回归测试真实执行", "passed" if ok else "failed",
                json.dumps(results, ensure_ascii=False), ["mvn test", "pytest -q"])
    else:
        add("五大模块单元/回归测试真实执行", "not_executed",
            "未设置 SYS_NFR_RUN_UNIT_TESTS=1，本次仅做结构/测试盘点；全量模块回归需在完整构建环境执行",
            ["tests/system-nfr/tn_sys_006_modular_docs_tests.py"])

    # 5. 单模块内部重构不破坏对外契约（静态：契约冻结 + 契约驱动测试）
    contract_tests = [p for p in ROOT.rglob("*Test*.java") if "contract" in p.name.lower() or "contract" in str(p).lower()]
    add("契约回归测试存在（支持模块重构不破坏对外契约）", "passed" if contract_tests else "failed",
        f"contract_related_test_files={len(contract_tests)}",
        [str(p.relative_to(ROOT)) for p in contract_tests[:5]])

    counts = {k: sum(1 for c in checks if c["status"] == k) for k in ("passed", "failed", "not_executed")}
    report = {
        "testId": "TN-SYS-006",
        "taskId": "TASK-71303401",
        "storyId": 71303400,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "checks": checks,
        "summary": counts,
        "acceptancePassed": counts["failed"] == 0 and counts["not_executed"] == 0,
        "blockers": [f"{c['item']}: {c['detail']}" for c in checks if c["status"] != "passed"],
    }
    out = EVID / "tn-sys-006.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-006 checks={len(checks)} summary={counts} acceptancePassed={report['acceptancePassed']} -> {out}")
    sys.exit(0 if report["acceptancePassed"] else 1)


if __name__ == "__main__":
    main()
