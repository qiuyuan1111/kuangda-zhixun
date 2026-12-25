"""TN-SYS-013 运维可观测性与告警验收核查脚本（SYS-NFR-013 / TASK-71303411）。

真实执行：静态核查五服务 /health、/metrics 暴露、日志字段与 JSON 格式配置、跨模块 trace_id 传递、
告警/面板配置及排障回滚文档；对缺失项如实记录 gaps，不伪造已配置。
"""
from __future__ import annotations

import json
import os
import re
import sys
import zipfile
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVID = Path(os.environ.get("SYS_NFR_EVIDENCE_DIR", "sys_nfr_evidence"))
EVID.mkdir(parents=True, exist_ok=True)
WORKSPACE = Path(os.environ.get("WORKSPACE_DIR", r"D:/Soft_Engineering/code"))
SERVICES = ["resource-service", "monitor-service", "search-service", "seatmap-service", "governance-service"]


def read(p: Path) -> str:
    return p.read_text(encoding="utf-8", errors="ignore")


def main():
    checks = []

    def add(item, status, detail, evidence=None):
        checks.append({"item": item, "status": status, "detail": detail, "evidence": evidence or []})

    health = {}
    metrics = {}
    trace = {}
    log_fields = {}
    for svc in SERVICES:
        base = ROOT / "services" / svc
        text = "\n".join(read(p) for p in base.rglob("*") if p.is_file() and p.suffix in {".yml", ".yaml", ".java", ".py"})
        if svc == "monitor-service":
            health[svc] = "@app.get(\"/health\"" in text or "/health" in text
            metrics[svc] = any(k in text for k in ["/metrics", "prometheus", "prometheus_fastapi_instrumentator"])
        else:
            yml = read(base / "src/main/resources/application.yml") if (base / "src/main/resources/application.yml").exists() else ""
            health[svc] = ("actuator" in text) or ("/health" in text)
            metrics[svc] = ("metrics" in yml and "exposure" in yml) or ("/metrics" in text)
        trace[svc] = "X-Trace-Id" in text or "traceId" in text or "trace_id" in text
        log_fields[svc] = {k: (k in text) for k in ["traceId", "errorCode", "code=", "operator", "version", "serviceName", "service"]}

    add("五服务 /health 健康检查端点存在（静态）", "passed" if all(health.values()) else "failed",
        json.dumps(health, ensure_ascii=False),
        ["services/search-service/src/main/java/cn/edu/cumt/campus/search/api/HealthController.java",
         "services/monitor-service/monitor/main.py"])
    add("五服务 /metrics 指标端点暴露（静态）", "passed" if all(metrics.values()) else "failed",
        json.dumps(metrics, ensure_ascii=False),
        ["services/*/src/main/resources/application.yml", "services/*/src/main/java", "services/monitor-service/monitor"])

    add("跨模块 trace_id 传递/日志关联（静态）", "passed" if all(trace.values()) else "failed",
        json.dumps(trace, ensure_ascii=False), ["services/*/src/main"])

    json_encoder = []
    for svc in SERVICES:
        base = ROOT / "services" / svc
        files = [p for p in base.rglob("*") if p.is_file() and p.suffix in {".xml", ".yml", ".yaml"} and "test" not in p.parts]
        if any("logstash" in read(p).lower() or "jsonencoder" in read(p).lower() or "json" in read(p).lower() and "log" in read(p).lower() for p in files):
            json_encoder.append(svc)
    json_logs_ok = len(json_encoder) == len(SERVICES)
    add("全服务统一 JSON 结构化日志（时间戳/级别/服务名/trace_id/操作者/版本号/错误码）",
        "passed" if json_logs_ok else "failed",
        f"json_log_config_detected={json_encoder}; "
        f"log_field_tokens={json.dumps(log_fields, ensure_ascii=False)}; "
        "当前服务日志为文本模式（含 event/traceId/code 等字段），未发现五服务统一 JSON encoder 配置，且并非所有日志含操作者/版本号",
        ["services/*/src/main/resources", "services/monitor-service/monitor"])

    tooling = []
    for pat in ["**/prometheus*.yml", "**/grafana/**", "**/alert*rules*", "**/alerts*.yml", "deploy/**/monitoring*"]:
        tooling += [str(p.relative_to(ROOT)) for p in ROOT.glob(pat) if p.is_file()]
    add("分级告警阈值与监控面板配置", "failed" if not tooling else "passed",
        f"alert/dashboard_config_files={tooling}", tooling or ["deploy/"])

    runbook = None
    docx_docs = sorted(WORKSPACE.glob("*.docx"),
                       key=lambda p: (0 if ("部署" in p.name or "运维" in p.name) else 1, p.name))
    for docx in docx_docs:
        try:
            with zipfile.ZipFile(docx) as z:
                text = re.sub(r"<[^>]+>", "", z.read("word/document.xml").decode("utf-8", "ignore"))
            if ("排障" in text or "故障处理" in text or "应急" in text or "回滚" in text) and "回滚" in text:
                runbook = docx.name
                break
        except Exception:  # noqa: BLE001
            continue
    add("常见故障排障与应急回滚运维手册", "passed" if runbook else "failed",
        f"workspace_runbook={runbook}; deploy READMEs: deploy/local/README.md, deploy/compose/README.md",
        [runbook] if runbook else [])

    add("10 路视频帧率与 GPU 资源利用率监控指标", "not_executed",
        "持续监控面板未部署到授权环境，本机无 GPU 指标采集；SRS 约定 GPU 监控仅在启用 T4 节点时验收",
        ["services/monitor-service/monitor"])

    counts = {k: sum(1 for c in checks if c["status"] == k) for k in ("passed", "failed", "not_executed")}
    report = {
        "testId": "TN-SYS-013",
        "taskId": "TASK-71303411",
        "storyId": 71303410,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "checks": checks,
        "summary": counts,
        "acceptancePassed": counts["failed"] == 0 and counts["not_executed"] == 0,
        "gaps": [f"{c['item']}: {c['detail']}" for c in checks if c["status"] != "passed"],
    }
    out = EVID / "tn-sys-013.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-013 checks={len(checks)} summary={counts} acceptancePassed={report['acceptancePassed']} -> {out}")
    sys.exit(0)


if __name__ == "__main__":
    main()
