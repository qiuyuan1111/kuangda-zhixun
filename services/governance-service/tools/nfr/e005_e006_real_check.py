"""TN-E-005 / TN-E-006 real-service verification against isolated MySQL + governance-service JAR.

Runs report export 5 times over the seeded 1000-ticket / 1000-event range,
measures latency, opens the generated DOCX and reconciles every statistic with
source-table SQL queries.

Environment:
  E56_BASE_URL (default http://127.0.0.1:28085)
  E56_ADMIN_TOKEN (required)
  E56_FROM / E56_TO (default 2026-12-16T00:00:00Z / 2026-12-16T00:16:39.999Z)
  E56_STORAGE_DIR (required: report storage dir of the running service)
  E56_OUTPUT_DIR (default target/nfr-evidence)
  MYSQL_HOST/MYSQL_PORT/MYSQL_USER/MYSQL_PWD/MYSQL_DB (required for reconciliation)
  MYSQL_BIN (default C:\\Program Files\\MySQL\\MySQL Server 8.0\\bin\\mysql.exe)
"""
from __future__ import annotations

import base64
import hashlib
import http.client
import json
import os
import re
import subprocess
import sys
import time
import uuid
import zipfile
from datetime import datetime, timezone
from urllib.parse import urlparse

ENV = os.environ
BASE = ENV.get("E56_BASE_URL", "http://127.0.0.1:28085")
ADMIN = ENV.get("E56_ADMIN_TOKEN", "")
FROM = ENV.get("E56_FROM", "2026-12-16T00:00:00Z")
TO = ENV.get("E56_TO", "2026-12-16T00:16:39.999Z")
STORAGE_DIR = ENV.get("E56_STORAGE_DIR", "")
OUTPUT_DIR = ENV.get("E56_OUTPUT_DIR", "target/nfr-evidence")
ROUNDS = int(ENV.get("E56_ROUNDS", "5"))
MYSQL_BIN = ENV.get("MYSQL_BIN", r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe")
MYSQL_HOST = ENV.get("MYSQL_HOST", "127.0.0.1")
MYSQL_PORT = ENV.get("MYSQL_PORT", "13306")
MYSQL_USER = ENV.get("MYSQL_USER", "svc_governance_app")
MYSQL_PWD = ENV.get("MYSQL_PWD", "")
MYSQL_DB = ENV.get("MYSQL_DB", "campus_governance_nfr")

if not ADMIN:
    print("E56_ADMIN_TOKEN is required", file=sys.stderr)
    sys.exit(2)


def http_request(method: str, path: str, headers: dict | None = None, body: bytes | None = None):
    u = urlparse(BASE)
    conn = http.client.HTTPConnection(u.hostname, u.port or 80, timeout=60)
    try:
        hdrs = dict(headers or {})
        if body is not None:
            hdrs["Content-Type"] = "application/json"
        conn.request(method, path, body=body, headers=hdrs)
        resp = conn.getresponse()
        raw = resp.read()
        return resp.status, raw
    finally:
        conn.close()


def sql_json(query: str):
    env = os.environ.copy()
    env["MYSQL_PWD"] = MYSQL_PWD
    r = subprocess.run(
        [MYSQL_BIN, f"-h{MYSQL_HOST}", f"-P{MYSQL_PORT}", f"-u{MYSQL_USER}",
         "--default-character-set=utf8mb4", "-N", "-B", "-e", query, MYSQL_DB],
        env=env, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if r.returncode != 0:
        raise RuntimeError("mysql failed: " + r.stderr[:500])
    out = []
    for line in r.stdout.splitlines():
        if line.strip():
            out.append(line.split("\t"))
    return out


def sql_scalar(query: str) -> int:
    rows = sql_json(query)
    return int(rows[0][0]) if rows and rows[0] else 0


def sql_counts(query: str) -> dict[str, int]:
    return {row[0]: int(row[1]) for row in sql_json(query) if len(row) >= 2}


def docx_lines(path: str) -> list[str]:
    with zipfile.ZipFile(path) as z:
        xml = z.read("word/document.xml").decode("utf-8", "ignore")
    xml = xml.replace("</w:p>", "\n")
    xml = re.sub(r"<[^>]+>", "", xml)
    for a, b in [("&lt;", "<"), ("&gt;", ">"), ("&amp;", "&"), ("&quot;", '"'), ("&apos;", "'")]:
        xml = xml.replace(a, b)
    return [line.strip() for line in xml.splitlines() if line.strip()]


def parse_section_counts(lines: list[str], start_marker: str, end_marker: str, label: str) -> dict[str, int]:
    start = lines.index(start_marker)
    end = lines.index(end_marker)
    result = {}
    for line in lines[start + 1:end]:
        if line.startswith(label + " "):
            key, value = line.rsplit("：", 1)
            result[key[len(label) + 1:]] = int(value.strip())
    return result


def value_after(lines: list[str], prefix: str) -> int:
    for line in lines:
        if line.startswith(prefix):
            return int(line[len(prefix):].strip())
    raise RuntimeError("missing line " + prefix)


def main():
    from_ts = FROM.replace("T", " ").replace("Z", "")
    to_ts = TO.replace("T", " ").replace("Z", "")
    # inclusive range over [from, to]
    where_tickets = f"WHERE created_at >= '{from_ts}' AND created_at <= '{to_ts}'"
    where_health = f"WHERE occurred_at >= '{from_ts}' AND occurred_at <= '{to_ts}'"
    expected = {
        "ticketTotal": sql_scalar(f"SELECT COUNT(*) FROM feedback_ticket {where_tickets}"),
        "ticketStatus": sql_counts(f"SELECT ticket_status, COUNT(*) FROM feedback_ticket {where_tickets} GROUP BY ticket_status"),
        "ticketType": sql_counts(f"SELECT problem_type, COUNT(*) FROM feedback_ticket {where_tickets} GROUP BY problem_type"),
        "healthTotal": sql_scalar(f"SELECT COUNT(*) FROM health_event {where_health}"),
        "healthStatus": sql_counts(f"SELECT status, COUNT(*) FROM health_event {where_health} GROUP BY status"),
        "healthSource": sql_counts(f"SELECT source_module, COUNT(*) FROM health_event {where_health} GROUP BY source_module"),
        "healthType": sql_counts(f"SELECT health_type, COUNT(*) FROM health_event {where_health} GROUP BY health_type"),
    }
    expected["repaired"] = expected["ticketStatus"].get("REPAIRED", 0)

    rounds = []
    last_report_id = None
    last_docx = None
    for i in range(ROUNDS):
        body = json.dumps({"from": FROM, "to": TO}).encode("utf-8")
        start = time.perf_counter()
        status, raw = http_request("POST", "/api/v1/governance/reports", {
            "Authorization": "Bearer " + ADMIN,
            "Idempotency-Key": f"nfr56-real-{i}-{uuid.uuid4()}",
            "X-Trace-Id": str(uuid.uuid4()),
        }, body)
        duration_ms = (time.perf_counter() - start) * 1000
        payload = json.loads(raw.decode("utf-8"))
        ok = status == 200 and payload.get("code") == 0 and payload.get("data", {}).get("status") == "SUCCESS"
        if not ok:
            raise RuntimeError(f"report failed status={status} body={raw[:300]!r}")
        report_id = payload["data"]["reportId"]
        docx_path = os.path.join(STORAGE_DIR, report_id + ".docx")
        exists = os.path.exists(docx_path)
        size = os.path.getsize(docx_path) if exists else 0
        rounds.append({"round": i + 1, "reportId": report_id, "durationMs": round(duration_ms, 2),
                       "docxExists": exists, "docxBytes": size, "withinThreshold": duration_ms <= 10000})
        last_report_id, last_docx = report_id, docx_path
        if not exists or duration_ms > 10000:
            raise RuntimeError("report export missing or too slow")

    durations = sorted(r["durationMs"] for r in rounds)
    perf_report = {
        "testId": "TN-E-005",
        "mode": "real isolated deployment: governance-service JAR + MySQL 8.0.26 campus_governance_nfr",
        "ticketCount": expected["ticketTotal"],
        "healthEventCount": expected["healthTotal"],
        "range": {"from": FROM, "to": TO},
        "rounds": ROUNDS,
        "thresholdMs": 10000,
        "avgMs": round(sum(durations) / len(durations), 2),
        "p95Ms": durations[max(0, int(len(durations) * 0.95) - 1)],
        "maxMs": durations[-1],
        "passed": durations[-1] <= 10000,
        "details": rounds,
        "generatedAt": datetime.now(timezone.utc).isoformat(),
    }
    os.makedirs(OUTPUT_DIR, exist_ok=True)
    with open(os.path.join(OUTPUT_DIR, "tn-e-005-real.json"), "w", encoding="utf-8") as fh:
        json.dump(perf_report, fh, ensure_ascii=False, indent=2)
    print(f"TN-E-005 real tickets={expected['ticketTotal']} health={expected['healthTotal']} "
          f"durations={[r['durationMs'] for r in rounds]} passed={perf_report['passed']}")

    lines = docx_lines(last_docx)
    with open(last_docx, "rb") as fh:
        docx_bytes = fh.read()
    checks = []
    mismatches = []

    def check(item, actual, exp):
        match = actual == exp
        checks.append({"item": item, "reportValue": actual, "sourceValue": exp, "match": match})
        if not match:
            mismatches.append(f"{item}: report={actual} source={exp}")

    check("工单总数", value_after(lines, "工单总数："), expected["ticketTotal"])
    check("工单状态分布", parse_section_counts(lines, "一、工单统计", "二、健康事件统计", "状态"), expected["ticketStatus"])
    check("工单类型分布", parse_section_counts(lines, "一、工单统计", "二、健康事件统计", "类型"), expected["ticketType"])
    check("已修复工单数", value_after(lines, "已修复工单数："), expected["repaired"])
    check("健康事件总数", value_after(lines, "健康事件总数："), expected["healthTotal"])
    check("健康事件状态分布", parse_section_counts(lines, "二、健康事件统计", "三、缺失数据说明", "状态"), expected["healthStatus"])
    check("健康事件来源分布", parse_section_counts(lines, "二、健康事件统计", "三、缺失数据说明", "来源"), expected["healthSource"])
    check("健康事件类型分布", parse_section_counts(lines, "二、健康事件统计", "三、缺失数据说明", "类型"), expected["healthType"])
    check("无缺失数据说明", "无缺失数据说明" in lines, True)
    check("不编造诊断结论", any(l.startswith("诊断结论：") or l.startswith("建议：") for l in lines), False)

    matched = sum(1 for c in checks if c["match"])
    correctness_report = {
        "testId": "TN-E-006",
        "mode": "real DOCX parsed from isolated deployment and reconciled against MySQL source tables",
        "reportId": last_report_id,
        "docxSha256": hashlib.sha256(docx_bytes).hexdigest(),
        "checkItems": len(checks),
        "matched": matched,
        "consistencyRate": matched / len(checks),
        "mismatches": mismatches,
        "checks": checks,
        "passed": not mismatches,
        "generatedAt": datetime.now(timezone.utc).isoformat(),
    }
    with open(os.path.join(OUTPUT_DIR, "tn-e-006-real.json"), "w", encoding="utf-8") as fh:
        json.dump(correctness_report, fh, ensure_ascii=False, indent=2)
    print(f"TN-E-006 real report={last_report_id} checks={len(checks)} matched={matched} rate={matched/len(checks)}")
    if mismatches:
        print("MISMATCHES", mismatches, file=sys.stderr)
        sys.exit(1)
    if not perf_report["passed"]:
        sys.exit(1)


if __name__ == "__main__":
    main()
