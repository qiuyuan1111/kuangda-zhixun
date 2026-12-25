"""TN-SYS-002 兼容性与百组联调验收核查脚本（SYS-NFR-02 / TASK-71303395）。

真实执行：
- 校验 contracts/ 中 33 个 SRS V4.5 §3.2 版本化接口编号覆盖（含 IF-A-12、IF-C-04/05、IF-D-01）；
- 解析全部 OpenAPI YAML、AsyncAPI YAML、6 个事件样例与 JSON Schema；
- 核查前后端分离（frontend/ 独立工程，不含后端源码）；
- 静态核查 C/B 的统一适配器接口（AsrPort/IntentParserPort/vision）存在；
- 对 100 组跨模块端到端联调与浏览器兼容性如实记录执行/阻塞状态（未执行不标记通过）。

环境变量：SYS_NFR_EVIDENCE_DIR（证据输出目录，默认 sys_nfr_evidence）
"""
from __future__ import annotations

import json
import os
import re
import sys
import zipfile
from datetime import datetime, timezone
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
EVID = Path(os.environ.get("SYS_NFR_EVIDENCE_DIR", "sys_nfr_evidence"))
EVID.mkdir(parents=True, exist_ok=True)
EXPECTED_IF = [
    "IF-A-01", "IF-A-02", "IF-A-03", "IF-A-04", "IF-A-05", "IF-A-06", "IF-A-07",
    "IF-A-08", "IF-A-09", "IF-A-10", "IF-A-11", "IF-A-12",
    "IF-B-01", "IF-B-02", "IF-B-03", "IF-B-04", "IF-B-05",
    "IF-C-01", "IF-C-02", "IF-C-03", "IF-C-04", "IF-C-05",
    "IF-D-01", "IF-D-02", "IF-D-03", "IF-D-04",
    "IF-E-01", "IF-E-02", "IF-E-03", "IF-E-04", "IF-E-05", "IF-E-06", "IF-E-07",
]


def read(p: Path) -> str:
    return p.read_text(encoding="utf-8", errors="ignore")


def main():
    checks = []

    def add(item, status, detail, evidence=None):
        checks.append({"item": item, "status": status, "detail": detail, "evidence": evidence or []})

    # 1. 33 个版本化接口编号覆盖
    found = set()
    for p in sorted((ROOT / "contracts").rglob("*")):
        if p.is_file() and p.suffix in {".yaml", ".yml", ".json", ".csv", ".md"}:
            found.update(re.findall(r"IF-[A-E]-\d+", read(p)))
    missing = sorted(set(EXPECTED_IF) - found)
    extra = sorted(found - set(EXPECTED_IF))
    add("33 个版本化数据契约接口编号覆盖", "passed" if len(found) >= 33 and not missing else "failed",
        f"found={len(found)} expected=33 missing={missing} extra={extra}",
        ["contracts/openapi/module-*.yaml", "contracts/openapi/campus-openapi.yaml", "contracts/asyncapi/asyncapi.yaml"])

    # 2. OpenAPI/AsyncAPI/样例解析
    openapi_files = sorted((ROOT / "contracts/openapi").glob("*.yaml"))
    asyncapi_files = sorted((ROOT / "contracts/asyncapi").glob("*.yaml"))
    examples = sorted((ROOT / "contracts/asyncapi/examples").glob("*.json"))
    schemas = sorted((ROOT / "contracts/asyncapi/schemas").glob("*.json"))
    parsed_ops = 0
    parse_errors = []
    for p in openapi_files:
        try:
            doc = yaml.safe_load(read(p))
            parsed_ops += sum(len(v) for v in (doc.get("paths") or {}).values() if isinstance(v, dict))
        except Exception as exc:  # noqa: BLE001
            parse_errors.append(f"{p.name}: {exc}")
    for p in asyncapi_files:
        try:
            yaml.safe_load(read(p))
        except Exception as exc:  # noqa: BLE001
            parse_errors.append(f"{p.name}: {exc}")
    for p in examples + schemas:
        try:
            json.loads(read(p))
        except Exception as exc:  # noqa: BLE001
            parse_errors.append(f"{p.name}: {exc}")
    add("OpenAPI/AsyncAPI/事件样例与 Schema 可解析", "passed" if not parse_errors and openapi_files else "failed",
        f"openapi={len(openapi_files)} asyncapi={len(asyncapi_files)} examples={len(examples)} schemas={len(schemas)} "
        f"operations={parsed_ops} errors={parse_errors}",
        [str(p.relative_to(ROOT)) for p in openapi_files + asyncapi_files])

    # 3. 前后端分离
    fe = ROOT / "frontend"
    backend_in_fe = [p for p in fe.rglob("*") if p.is_file() and p.suffix in {".java", ".py", ".go", ".cs", ".cpp"}]
    fe_ok = (fe / "package.json").is_file() and (fe / "src").is_dir() and not backend_in_fe
    add("严格前后端分离（frontend 独立工程、无后端源码混入）", "passed" if fe_ok else "failed",
        f"frontend/package.json={(fe / 'package.json').is_file()} frontend/src={(fe / 'src').is_dir()} "
        f"backend_files_in_frontend={len(backend_in_fe)}",
        ["frontend/package.json", "frontend/vite.config.ts"])

    # 4. 视觉/LLM/ASR 适配器静态核查
    adapters = []
    for base, names in [
        (ROOT / "services/search-service/src/main/java", ["AsrPort.java", "IntentParserPort.java", "HttpAsrAdapter.java"]),
        (ROOT / "services/monitor-service/monitor", ["vision.py", "application.py"]),
    ]:
        for name in names:
            hits = list(base.rglob(name)) if base.exists() else []
            if hits:
                adapters.append(str(hits[0].relative_to(ROOT)))
    add("视觉识别/LLM/ASR 统一适配器接口存在（静态）", "passed" if len(adapters) >= 4 else "failed",
        f"adapter_files={adapters}", adapters)
    add("适配器替换至少两种底层引擎的实测", "not_executed",
        "仓库无第三方 LLM/ASR 双引擎实现与凭据；本次仅完成接口存在性静态核查，未执行双引擎替换回归",
        ["services/search-service/src/main/java/cn/edu/cumt/campus/search/domain/port/AsrPort.java"])

    # 5. 100 组跨模块端到端联调
    e2e_files = [p for p in (ROOT / "tests/e2e").rglob("*") if p.is_file() and p.name != "README.md"]
    add("跨模块 100 组端到端联调用例通过率 100%", "not_executed",
        f"tests/e2e 下可执行脚本数={len(e2e_files)}（当前仅有 README）；本次未在五服务全链路环境执行 100 组联调，"
        "不将设计/单测结果替代为联调通过",
        ["tests/e2e/README.md"])

    # 6. 浏览器兼容性
    add("Chrome/Edge/Safari 近两版浏览器兼容性", "not_executed",
        "本机为 Windows 且未安装 Playwright/浏览器自动化环境，无 Safari；仅核查 Vite 前端工程存在，未执行三浏览器矩阵实测",
        ["frontend/package.json", "frontend/vite.config.ts"])

    counts = {k: sum(1 for c in checks if c["status"] == k) for k in ("passed", "failed", "not_executed")}
    report = {
        "testId": "TN-SYS-002",
        "taskId": "TASK-71303395",
        "storyId": 71303394,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "repoRoot": str(ROOT),
        "checks": checks,
        "summary": counts,
        "acceptancePassed": counts["failed"] == 0 and counts["not_executed"] == 0,
        "blockers": [f"{c['item']}: {c['detail']}" for c in checks if c["status"] != "passed"],
    }
    out = EVID / "tn-sys-002.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-002 checks={len(checks)} summary={counts} acceptancePassed={report['acceptancePassed']} -> {out}")
    sys.exit(0 if report["acceptancePassed"] else 1)


if __name__ == "__main__":
    main()
