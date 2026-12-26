"""TN-SYS-009 跨模块功能正确性对账脚本（SYS-NFR-09 / TASK-71303407）。

真实执行：
- 核验 E 模块 Word 报告与源表对账证据（tn-e-006*.json，一致率 100%）；
- 静态核查 C 的开放资格/入座确认/推送限制推荐策略与测试（SeatAvailabilityPolicy 等）；
- 静态核查 Agent 安全策略与测试（AgentSafetyPolicy，零编造约束）；
- 如实记录跨模块实时推荐对账与 LLM 在线抽检未执行项。
"""
from __future__ import annotations

import json
import os
import re
import sys
from datetime import datetime, timezone
from pathlib import Path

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

    # 1. Word 报告 100% 一致
    w = next((E_EVID / n for n in ["tn-e-006-real.json", "tn-e-006.json"] if (E_EVID / n).exists()), None)
    if w:
        d = json.loads(read(w))
        ok = d.get("consistencyRate") == 1.0 and d.get("passed") is True
        add("Word 运营报告统计数与源表一致率 100%", "passed" if ok else "failed",
            f"matched={d.get('matched')}/{d.get('checkItems')} rate={d.get('consistencyRate')} reportId={d.get('reportId')}",
            [str(w)])
    else:
        add("Word 运营报告统计数与源表一致率 100%", "not_executed", "未找到 E 报告对账证据 tn-e-006*.json")

    # 2. C 推荐策略：A 资格 + B 入座确认 + E 限制
    policy = ROOT / "services/search-service/src/main/java/cn/edu/cumt/campus/search/domain/policy/SeatAvailabilityPolicy.java"
    policy_tests = ROOT / "services/search-service/src/test/java/cn/edu/cumt/campus/search/domain/policy/SeatAvailabilityPolicyTest.java"
    ptext = read(policy) if policy.exists() else ""
    ttext = read(policy_tests) if policy_tests.exists() else ""
    policy_ok = policy.exists() and "restriction" in ptext.lower() and "restricted" in ttext
    add("C 推荐可用座位策略包含资格/入座确认/E 限制（静态 + 测试存在）",
        "passed" if policy_ok else "failed",
        f"policyHasRestriction={'restriction' in ptext.lower()} testCoversRestricted={'restricted' in ttext}",
        [str(policy.relative_to(ROOT)), str(policy_tests.relative_to(ROOT))] if policy_ok else [])

    # 3. Agent 零编造策略
    safety = ROOT / "services/search-service/src/main/java/cn/edu/cumt/campus/search/domain/policy/AgentSafetyPolicy.java"
    safety_test = ROOT / "services/search-service/src/test/java/cn/edu/cumt/campus/search/domain/policy/AgentSafetyPolicyTest.java"
    add("寻座助手 Agent 安全策略与测试存在（静态）",
        "passed" if safety.exists() and safety_test.exists() else "failed",
        f"AgentSafetyPolicy={safety.exists()} AgentSafetyPolicyTest={safety_test.exists()}",
        [str(safety.relative_to(ROOT)), str(safety_test.relative_to(ROOT))] if safety.exists() else [])

    # 4. A/B 相关测试资产
    a_tests = [p for p in (ROOT / "services/resource-service/src/test").rglob("*.java")] if (ROOT / "services/resource-service/src/test").exists() else []
    b_tests = [p for p in (ROOT / "services/monitor-service/tests").glob("*.py")] if (ROOT / "services/monitor-service/tests").exists() else []
    add("A 开放资格与 B 入座确认自动化测试资产存在", "passed" if len(a_tests) > 0 and len(b_tests) > 0 else "failed",
        f"A_test_files={len(a_tests)} B_test_files={len(b_tests)}",
        ["services/resource-service/src/test", "services/monitor-service/tests"])

    # 5. 未执行项
    add("跨模块实时推荐零错误推荐对账（A 资格×B 确认×E 限制×C 推荐×D 详情，100 组）", "not_executed",
        "未启动完整五服务实时联调环境执行跨模块推荐对账；已完成策略代码/测试存在性与 E 报告对账核查，不将静态核查替代为实时零错误结论",
        ["tests/e2e/README.md"])
    add("寻座助手在线回答零编造抽检（真实 LLM 调用）", "not_executed",
        "本机未配置可用 LLM 凭据与在线推理环境；仅核查 AgentSafetyPolicy 静态策略与测试存在，未执行真实模型回答抽检",
        [str(safety.relative_to(ROOT)) if safety.exists() else "services/search-service"])

    counts = {k: sum(1 for c in checks if c["status"] == k) for k in ("passed", "failed", "not_executed")}
    report = {
        "testId": "TN-SYS-009",
        "taskId": "TASK-71303407",
        "storyId": 71303406,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "checks": checks,
        "summary": counts,
        "acceptancePassed": counts["failed"] == 0 and counts["not_executed"] == 0,
        "blockers": [f"{c['item']}: {c['detail']}" for c in checks if c["status"] != "passed"],
    }
    out = EVID / "tn-sys-009.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-009 checks={len(checks)} summary={counts} acceptancePassed={report['acceptancePassed']} -> {out}")
    sys.exit(0 if report["acceptancePassed"] else 1)


if __name__ == "__main__":
    main()
