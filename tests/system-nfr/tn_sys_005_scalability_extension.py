"""TN-SYS-005 水平扩容与业务扩展验收核查脚本（SYS-NFR-05 / TASK-71303399）。

真实执行：
- 静态核查 C 查询服务无状态设计（无 HttpSession/本地会话态），检查本地+分布式缓存分层代码与配置；
- 核查各业务维度（教室/布局/开放规则/模型/LLM/ASR/故障类型/报告模板）的配置化扩展点；
- 复用 E 模块 TN-E-010 配置化扩展实测（新故障类别/规则/报告模板零核心代码改动）；
- 如实登记双副本水平扩容与全维度回归未在完整栈执行的部分。

环境变量：SYS_NFR_EVIDENCE_DIR、E_NFR_EVIDENCE_DIR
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
E_EVID = Path(os.environ.get("E_NFR_EVIDENCE_DIR", "D:/Soft_Engineering/.qoder_state/e_nfr_evidence"))


def read(p: Path) -> str:
    return p.read_text(encoding="utf-8", errors="ignore")


def main():
    checks = []

    def add(item, status, detail, evidence=None):
        checks.append({"item": item, "status": status, "detail": detail, "evidence": evidence or []})

    c_main = ROOT / "services/search-service/src/main"
    c_text = "\n".join(read(p) for p in c_main.rglob("*.java")) if c_main.exists() else ""
    session_hits = re.findall(r"HttpSession|@SessionScope|session\\.setAttribute|ConcurrentHashMap<[^>]*(user|student)", c_text)
    add("核心查询服务 C 无状态设计（静态：无会话态/本地用户态）", "passed" if c_main.exists() and not session_hits else "failed",
        f"session_state_hits={session_hits[:5]}", ["services/search-service/src/main/java"])

    c_yml = read(ROOT / "services/search-service/src/main/resources/application.yml")
    cache_java = "\n".join(read(p) for p in c_main.rglob("*cache*.java")) if c_main.exists() else ""
    cache_layers = {
        "local_cache": any(k in c_text for k in ["Caffeine", "ProjectionCache", "LocalCache", "CacheFactory"]),
        "distributed_cache": ("redis" in c_yml.lower()) or ("spring-boot-starter-data-redis" in read(ROOT / "services/search-service/pom.xml")) or any(k in c_text for k in ["RedisTemplate", "Jedis", "Lettuce"]),
        "cache_ttl_config": "cache:" in c_yml and "eligibility-ttl-seconds" in c_yml,
    }
    add("多级缓存分层（本地缓存 + Redis/分布式缓存配置，静态）",
        "passed" if all(cache_layers.values()) else "failed",
        json.dumps(cache_layers) + " ; 现状：C 仅实现了进程内 TTL 缓存（InMemoryProjectionCacheFactory/TtlCache），仓库内未发现 Redis/分布式缓存接入",
        ["services/search-service/src/main/resources/application.yml",
         "services/search-service/src/main/java/cn/edu/cumt/campus/search/infrastructure/cache/InMemoryProjectionCacheFactory.java"])

    # 业务维度扩展点静态核查
    dims = {}

    def has_files(pattern_paths):
        found = []
        for p in pattern_paths:
            if p.exists():
                found.extend(str(x.relative_to(ROOT)) for x in p.rglob("*") if x.is_file())
        return found

    dims["classroom_layout_rule_config"] = bool(
        has_files([ROOT / "database/resource/migration"]) and
        (ROOT / "services/resource-service").exists() and
        re.search(r"properties|room|notice|rule", read(ROOT / "services/resource-service/src/main/resources/application.yml"), re.I))
    dims["vision_model_adapter"] = (ROOT / "services/monitor-service/monitor/vision.py").exists()
    dims["llm_asr_adapter"] = (ROOT / "services/search-service/src/main/java/cn/edu/cumt/campus/search/domain/port/IntentParserPort.java").exists() and \
                              (ROOT / "services/search-service/src/main/java/cn/edu/cumt/campus/search/domain/port/AsrPort.java").exists()
    dims["fault_type_and_word_template_config"] = (ROOT / "services/governance-service/src/main/resources/report-templates/default-v1.txt").exists() and \
        "stale-thresholds" in read(ROOT / "services/governance-service/src/main/resources/application.yml")
    add("业务维度配置化扩展点静态核查", "passed" if all(dims.values()) else "failed",
        json.dumps(dims, ensure_ascii=False),
        ["services/governance-service/src/main/resources/application.yml",
         "services/search-service/src/main/java/cn/edu/cumt/campus/search/domain/port/AsrPort.java",
         "services/monitor-service/monitor/vision.py"])

    te = E_EVID / "tn-e-010.json"
    if te.exists():
        d = json.loads(read(te))
        add("E 模块配置化扩展实测（新故障类别/超时规则/报告模板 V2，核心代码零修改）",
            "passed" if d.get("passed") else "failed",
            f"templateVersion={d.get('templateVersion')} coreCodeModified={d.get('coreCodeModifiedForExtension')} "
            f"reportId={d.get('reportId')}", [str(te)])
    else:
        add("E 模块配置化扩展实测（新故障类别/超时规则/报告模板 V2，核心代码零修改）", "not_executed", f"未找到 {te}")

    add("生产级别水平双副本部署与流量分发实测", "not_executed",
        "未在完整五服务栈/负载均衡下启动两个 C 副本并实测流量分发；仅完成无状态与缓存分层静态核查，"
        "E 独立部署已由 TN-E-012 实测，不替代系统级水平扩容验证", ["deploy/local/README.md"])

    add("新增教学楼/规则/模型/模板的全系统回归通过率 100%", "not_executed",
        "全系统跨模块业务扩展回归需完整服务与各模块测试环境；本次仅验证 E 配置扩展实测与静态扩展点，"
        "其余维度回归未执行、不标记通过", ["tests/e2e/README.md"])

    counts = {k: sum(1 for c in checks if c["status"] == k) for k in ("passed", "failed", "not_executed")}
    report = {
        "testId": "TN-SYS-005",
        "taskId": "TASK-71303399",
        "storyId": 71303398,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "checks": checks,
        "summary": counts,
        "acceptancePassed": counts["failed"] == 0 and counts["not_executed"] == 0,
        "blockers": [f"{c['item']}: {c['detail']}" for c in checks if c["status"] != "passed"],
    }
    out = EVID / "tn-sys-005.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-005 checks={len(checks)} summary={counts} acceptancePassed={report['acceptancePassed']} -> {out}")
    sys.exit(0)


if __name__ == "__main__":
    main()
