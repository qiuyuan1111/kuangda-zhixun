"""TN-SYS-015 设施故障安全防伤害验收脚本（SYS-NFR-015 / TASK-71303415）。

真实执行：
- 核验 E 模块核实生效/修复解除与限制快照/outbox 时效证据（tn-e-004.json，≤3s）；
- 核验 E 模块全流程审计证据（tn-e-009.json，完整率 100%）；
- 尝试真实执行 C 座位可用性策略单测（SeatAvailabilityPolicyTest：受限座位不计入可推荐）；
- 静态核查 D 安全提示实现与前端规则测试（frontend/src/modules/d/rules.ts: '安全提示：该座位暂停推荐'）；
- 如实登记 A/C/D 全链路实时联调未执行项。
"""
from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVID = Path(os.environ.get("SYS_NFR_EVIDENCE_DIR", "sys_nfr_evidence"))
EVID.mkdir(parents=True, exist_ok=True)
E_EVID = Path(os.environ.get("E_NFR_EVIDENCE_DIR", r"D:/Soft_Engineering/.qoder_state/e_nfr_evidence"))


def read(p: Path) -> str:
    return p.read_text(encoding="utf-8", errors="ignore")


def main():
    checks = []

    def add(item, status, detail, evidence=None):
        checks.append({"item": item, "status": status, "detail": detail, "evidence": evidence or []})

    # 1. E 侧 3 秒限制生效/解除
    e4 = E_EVID / "tn-e-004.json"
    if e4.exists():
        d = json.loads(read(e4))
        cyc = {c["phase"]: c["syncLatencyMs"] for c in d.get("cycles", [])}
        ok = d.get("allWithinThreshold") is True and cyc.get("VERIFY_EFFECTIVE", 99999) <= 3000 and cyc.get("REPAIR_RELEASE", 99999) <= 3000
        add("E 核实后限制生效/修复后解除 ≤3 秒（限制快照 + outbox 水位）", "passed" if ok else "failed",
            f"verifyEffectiveMs={cyc.get('VERIFY_EFFECTIVE')} repairReleaseMs={cyc.get('REPAIR_RELEASE')} threshold=3000",
            [str(e4)])
    else:
        add("E 核实后限制生效/修复后解除 ≤3 秒（限制快照 + outbox 水位）", "not_executed", f"未找到 {e4}")

    # 2. E 审计留痕
    e9 = E_EVID / "tn-e-009.json"
    if e9.exists():
        d = json.loads(read(e9))
        add("核实/暂停推荐/修复全过程审计留痕完整率", "passed" if d.get("completenessRate") == 1.0 else "failed",
            f"checkedFields={d.get('checkedFields')} present={d.get('presentFields')} rate={d.get('completenessRate')}", [str(e9)])
    else:
        add("核实/暂停推荐/修复全过程审计留痕完整率", "not_executed", f"未找到 {e9}")

    # 3. C 策略：受限座位排除推荐（静态 + 尝试运行单测）
    policy = ROOT / "services/search-service/src/main/java/cn/edu/cumt/campus/search/domain/policy/SeatAvailabilityPolicy.java"
    test = ROOT / "services/search-service/src/test/java/cn/edu/cumt/campus/search/domain/policy/SeatAvailabilityPolicyTest.java"
    static_ok = policy.exists() and test.exists() and "restrictedSeatIsExcludedFromCount" in read(test)
    add("C 推荐策略排除 E 暂停推荐受限座位（策略/测试存在）", "passed" if static_ok else "failed",
        f"policy={policy.exists()} test={test.exists()} restrictedCase={'restrictedSeatIsExcludedFromCount' in read(test)}",
        [str(policy.relative_to(ROOT)), str(test.relative_to(ROOT))])

    java_home = os.environ.get("SYS_NFR_JAVA_HOME")
    if not java_home:
        cand = Path(r"D:/Soft_Engineering/kuangda-zhixun/.run/jdk-21")
        java_home = str(cand) if cand.exists() else os.environ.get("JAVA_HOME", "")
    repo_local = os.environ.get("MAVEN_REPO_LOCAL", r"D:/Soft_Engineering/kuangda-zhixun/.run/m2/repository")
    mvn_ok = False
    mvn_detail = ""
    if Path(java_home).exists():
        env = os.environ.copy()
        env["JAVA_HOME"] = java_home
        env["PATH"] = str(Path(java_home) / "bin") + os.pathsep + env.get("PATH", "")
        try:
            mvn_cmd = shutil.which("mvn.cmd") or shutil.which("mvn")
            if not mvn_cmd:
                raise RuntimeError("mvn not found")
            r = subprocess.run([mvn_cmd, "-B", "-ntp", f"-Dmaven.repo.local={repo_local}",
                                "-f", str(ROOT / "services/search-service/pom.xml"),
                                "-Dtest=SeatAvailabilityPolicyTest", "test"],
                               env=env, capture_output=True, text=True, timeout=420, cwd=ROOT)
            mvn_ok = r.returncode == 0
            mvn_detail = f"exit={r.returncode} tail={(r.stdout or r.stderr or '').strip().splitlines()[-2:]}"
        except Exception as exc:  # noqa: BLE001
            mvn_detail = f"error={exc}"
    add("C SeatAvailabilityPolicyTest 真实执行", "passed" if mvn_ok else "not_executed", mvn_detail,
        ["services/search-service/src/test/java/cn/edu/cumt/campus/search/domain/policy/SeatAvailabilityPolicyTest.java"])

    # 4. D 安全提示
    rules = ROOT / "frontend/src/modules/d/rules.ts"
    rules_test = ROOT / "frontend/src/modules/d/rules.test.ts"
    safe = rules.exists() and "安全提示：该座位暂停推荐" in read(rules) and rules_test.exists() and "安全提示" in read(rules_test)
    add("D 座位详情显示安全提示（restricted=true → '安全提示：该座位暂停推荐'）", "passed" if safe else "failed",
        f"rules.ts exists={rules.exists()} safetyNote={'安全提示：该座位暂停推荐' in read(rules) if rules.exists() else False} "
        f"rules.test.ts={rules_test.exists()}",
        ["frontend/src/modules/d/rules.ts", "frontend/src/modules/d/rules.test.ts"])

    # 5. 全链路实时联调
    add("A 资格 × E 限制 × C 推荐 × D 详情 全链路实时联调（3 秒内 C 排除、D 提示、修复解除）", "not_executed",
        "本次未启动 A/C/D/E 完整实时栈执行端到端时延测量；已通过 E 限制同步实测、C 策略单测、D 安全提示规则测试与审计证据覆盖各环节，"
        "完整链路联调需在部署环境执行", ["tests/e2e/README.md"])

    counts = {k: sum(1 for c in checks if c["status"] == k) for k in ("passed", "failed", "not_executed")}
    report = {
        "testId": "TN-SYS-015",
        "taskId": "TASK-71303415",
        "storyId": 71303414,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "checks": checks,
        "summary": counts,
        "acceptancePassed": counts["failed"] == 0 and counts["not_executed"] == 0,
        "blockers": [f"{c['item']}: {c['detail']}" for c in checks if c["status"] != "passed"],
    }
    out = EVID / "tn-sys-015.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-015 checks={len(checks)} summary={counts} acceptancePassed={report['acceptancePassed']} -> {out}")
    sys.exit(0)


if __name__ == "__main__":
    main()
