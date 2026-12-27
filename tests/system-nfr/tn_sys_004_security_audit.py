"""TN-SYS-004 全系统安全与越权验收核查脚本（SYS-NFR-04 / TASK-71303397）。

真实执行：
- 解析 contracts/openapi，统计带 security / x-allowed-principals 的受保护操作；
- 静态扫描 A–E 鉴权/角色/对象级校验实现与敏感字段/日志脱敏线索；
- 复用并校验 E 模块真实越权测试证据 tn-e-008.json（33/33 拦截）与审计证据 tn-e-009.json；
- 如实登记需要五服务实时联调环境才能完成的跨模块越权实测为未执行，不伪造通过。

环境变量：SYS_NFR_EVIDENCE_DIR、E_NFR_EVIDENCE_DIR（默认 ROOT.parent/.qoder_state/e_nfr_evidence，仓库相对推断）
"""
from __future__ import annotations

import json
import os
import re
import sys
from datetime import datetime, timezone
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
EVID = Path(os.environ.get("SYS_NFR_EVIDENCE_DIR", "sys_nfr_evidence"))
EVID.mkdir(parents=True, exist_ok=True)
DEFAULT_E_EVID = ROOT.parent / ".qoder_state" / "e_nfr_evidence"
E_EVID = Path(os.environ.get("E_NFR_EVIDENCE_DIR", str(DEFAULT_E_EVID)))


def read(p: Path) -> str:
    return p.read_text(encoding="utf-8", errors="ignore")


def main():
    checks = []

    def add(item, status, detail, evidence=None):
        checks.append({"item": item, "status": status, "detail": detail, "evidence": evidence or []})

    # 1. 契约安全声明与允许主体
    protected = 0
    total_ops = 0
    principal_ops = 0
    for p in sorted((ROOT / "contracts/openapi").glob("module-*.yaml")):
        doc = yaml.safe_load(read(p)) or {}
        for path, ops in (doc.get("paths") or {}).items():
            for method, op in (ops or {}).items():
                if method.lower() not in {"get", "post", "put", "patch", "delete"} or not isinstance(op, dict):
                    continue
                total_ops += 1
                if op.get("security"):
                    protected += 1
                if op.get("x-allowed-principals"):
                    principal_ops += 1
    add("接口契约安全声明与允许主体标注", "passed" if total_ops > 0 and protected == total_ops else "failed",
        f"module_operations={total_ops} with_security={protected} with_allowed_principals={principal_ops}",
        ["contracts/openapi/module-a.yaml", "contracts/openapi/module-b.yaml", "contracts/openapi/module-c.yaml",
         "contracts/openapi/module-d.yaml", "contracts/openapi/module-e.yaml"])

    # 2. 各服务鉴权/角色校验静态线索
    auth_evidence = []
    for svc in ["resource-service", "monitor-service", "search-service", "seatmap-service", "governance-service"]:
        base = ROOT / "services" / svc
        hits = [p for p in base.rglob("*") if p.is_file() and p.suffix in {".java", ".py"} and
                re.search(r"authorization|Bearer|Principal|role|authenticate|requireAdmin|requireService",
                          read(p), re.IGNORECASE)]
        auth_evidence.append({"service": svc, "auth_files": len(hits),
                              "sample": [str(h.relative_to(ROOT)) for h in hits[:3]]})
    add("五服务鉴权/角色校验代码存在（静态）",
        "passed" if all(x["auth_files"] > 0 for x in auth_evidence) else "failed",
        json.dumps(auth_evidence, ensure_ascii=False),
        [e for x in auth_evidence for e in x["sample"]])

    # 3. E 模块真实越权测试证据
    tl = E_EVID / "tn-e-008.json"
    if tl.exists():
        d = json.loads(read(tl))
        ok = d.get("intercepted") == d.get("cases") and d.get("interceptionRate") == 1.0
        add("E 模块角色/对象级越权实测（33 项）", "passed" if ok else "failed",
            f"cases={d.get('cases')} intercepted={d.get('intercepted')} rate={d.get('interceptionRate')}", [str(tl)])
    else:
        add("E 模块角色/对象级越权实测（33 项）", "not_executed", f"未找到证据 {tl}")

    # 4. 审计留痕证据
    ae = E_EVID / "tn-e-009.json"
    if ae.exists():
        d = json.loads(read(ae))
        ok = d.get("completenessRate") == 1.0
        add("E 模块审计字段完整率实测", "passed" if ok else "failed",
            f"checkedFields={d.get('checkedFields')} presentFields={d.get('presentFields')} rate={d.get('completenessRate')}",
            [str(ae)])
    else:
        add("E 模块审计字段完整率实测", "not_executed", f"未找到证据 {ae}")

    # 5. 监测结果隐私静态核查（B 输出模型不含学生身份字段）
    b_api = ROOT / "services/monitor-service/monitor/api.py"
    b_text = read(b_api) if b_api.exists() else ""
    identity_fields = [f for f in ["studentId", "student_id", "studentName", "userName", "faceImage"]
                       if f.lower() in b_text.lower()]
    add("B 监测输出不含身份隐私字段（静态）", "passed" if b_api.exists() and not identity_fields else "failed",
        f"identity_fields_in_monitor_api={identity_fields}", ["services/monitor-service/monitor/api.py"])

    # 6. 凭据/日志脱敏静态扫描（源码中不出现明文口令/私钥/固定密钥）
    sensitive_patterns = [
        r"BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY",
        r"(?i)password\s*=\s*['\"][^'\"]{6,}['\"]",
        r"(?i)secret\s*=\s*['\"][A-Za-z0-9+/=]{16,}['\"]",
    ]
    hits = []
    for p in ROOT.rglob("*"):
        if not p.is_file() or p.suffix not in {".java", ".py", ".ts", ".vue", ".js", ".yml", ".yaml", ".json"}:
            continue
        rel = str(p.relative_to(ROOT)).replace("\\", "/")
        if rel.startswith(("services/governance-service/target/", "frontend/node_modules/")) or "/src/test/" in rel \
                or "/tests/" in rel:
            continue
        text = read(p)
        for pat in sensitive_patterns:
            if re.search(pat, text):
                hits.append(rel)
                break
    add("源码/配置无明文私钥或硬编码口令（静态扫描）", "passed" if not hits else "failed",
        f"suspicious_files={hits[:20]} total={len(hits)}", hits[:20])

    # 7. 跨模块实时安全矩阵（A/B/C/D 服务需完整五服务与鉴权链）
    add("全系统跨模块越权实时联调测试（A/B/C/D 接口矩阵）", "not_executed",
        "本次未启动完整五服务+网关/认证链进行 A/B/C/D 实时越权请求；已完成契约、鉴权代码、E 实测证据与脱敏静态核查，"
        "跨模块实时拦截率需在完整栈环境补测", ["tests/e2e/README.md"])

    counts = {k: sum(1 for c in checks if c["status"] == k) for k in ("passed", "failed", "not_executed")}
    report = {
        "testId": "TN-SYS-004",
        "taskId": "TASK-71303397",
        "storyId": 71303396,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "checks": checks,
        "summary": counts,
        "acceptancePassed": counts["failed"] == 0 and counts["not_executed"] == 0,
        "blockers": [f"{c['item']}: {c['detail']}" for c in checks if c["status"] != "passed"],
    }
    out = EVID / "tn-sys-004.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-004 checks={len(checks)} summary={counts} acceptancePassed={report['acceptancePassed']} -> {out}")
    sys.exit(0 if report["acceptancePassed"] else 1)


if __name__ == "__main__":
    main()
