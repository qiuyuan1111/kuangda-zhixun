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
HTTP_TIMEOUT_SECONDS = 60
MYSQL_ERROR_PREVIEW_LENGTH = 500
REPORT_THRESHOLD_MS = 10000
ROUND_PRECISION = 2

if not ADMIN:
    print("E56_ADMIN_TOKEN is required", file=sys.stderr)
    sys.exit(2)


def http_request(
    method: str, path: str, headers: dict | None = None, body: bytes | None = None
) -> tuple[int, bytes]:
    """发送 HTTP 请求并返回状态码与原始响应体。
    Args:
        method: HTTP 方法。
        path: 请求路径。
        headers: 附加请求头。
        body: 可选请求体字节。
    Returns:
        状态码与响应体字节。
    """
    url = urlparse(BASE)
    connection = http.client.HTTPConnection(
        url.hostname, url.port or 80, timeout=HTTP_TIMEOUT_SECONDS)
    try:
        request_headers = dict(headers or {})
        if body is not None:
            request_headers["Content-Type"] = "application/json"
        connection.request(method, path, body=body, headers=request_headers)
        response = connection.getresponse()
        raw = response.read()
        return response.status, raw
    finally:
        connection.close()


def sql_json(query: str) -> list[list[str]]:
    """通过 mysql CLI 执行查询并返回制表符分隔的行列表。
    Args:
        query: 只读 SQL 查询语句。
    Returns:
        每行字段组成的二维列表。
    Raises:
        RuntimeError: mysql 执行失败。
    """
    env = os.environ.copy()
    env["MYSQL_PWD"] = MYSQL_PWD
    result = subprocess.run(
        [MYSQL_BIN, f"-h{MYSQL_HOST}", f"-P{MYSQL_PORT}", f"-u{MYSQL_USER}",
         "--default-character-set=utf8mb4", "-N", "-B", "-e", query, MYSQL_DB],
        env=env, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if result.returncode != 0:
        raise RuntimeError("mysql failed: " + result.stderr[:MYSQL_ERROR_PREVIEW_LENGTH])
    rows: list[list[str]] = []
    for line in result.stdout.splitlines():
        if line.strip():
            rows.append(line.split("\t"))
    return rows


def sql_scalar(query: str) -> int:
    """执行标量查询并返回首行首列的整数结果（无数据返回 0）。"""
    rows = sql_json(query)
    return int(rows[0][0]) if rows and rows[0] else 0


def sql_counts(query: str) -> dict[str, int]:
    """执行两列分组查询并返回键到计数的字典。"""
    return {row[0]: int(row[1]) for row in sql_json(query) if len(row) >= 2}


def docx_lines(path: str) -> list[str]:
    """提取 DOCX 正文的非空文本行。"""
    with zipfile.ZipFile(path) as archive:
        xml = archive.read("word/document.xml").decode("utf-8", "ignore")
    xml = xml.replace("</w:p>", "\n")
    xml = re.sub(r"<[^>]+>", "", xml)
    for a, b in [("&lt;", "<"), ("&gt;", ">"), ("&amp;", "&"), ("&quot;", '"'), ("&apos;", "'")]:
        xml = xml.replace(a, b)
    return [line.strip() for line in xml.splitlines() if line.strip()]


def parse_section_counts(
    lines: list[str], start_marker: str, end_marker: str, label: str
) -> dict[str, int]:
    """解析报告指定章节内的标签计数行。"""
    start = lines.index(start_marker)
    end = lines.index(end_marker)
    result = {}
    for line in lines[start + 1:end]:
        if line.startswith(label + " "):
            key, value = line.rsplit("：", 1)
            result[key[len(label) + 1:]] = int(value.strip())
    return result


def value_after(lines: list[str], prefix: str) -> int:
    """返回首个以 prefix 开头的行中的整数（缺失时抛出 RuntimeError）。"""
    for line in lines:
        if line.startswith(prefix):
            return int(line[len(prefix):].strip())
    raise RuntimeError("missing line " + prefix)


def main() -> None:
    """执行 TN-E-005/006 真实验证并写出 JSON 证据，失败时以非零码退出。"""
    from_ts = FROM.replace("T", " ").replace("Z", "")
    to_ts = TO.replace("T", " ").replace("Z", "")
    # inclusive range over [from, to]
    where_tickets = f"WHERE created_at >= '{from_ts}' AND created_at <= '{to_ts}'"
    where_health = f"WHERE occurred_at >= '{from_ts}' AND occurred_at <= '{to_ts}'"
    expected = {
        "ticketTotal": sql_scalar(f"SELECT COUNT(*) FROM feedback_ticket {where_tickets}"),
        "ticketStatus": sql_counts(
            f"SELECT ticket_status, COUNT(*) FROM feedback_ticket {where_tickets} "
            "GROUP BY ticket_status"),
        "ticketType": sql_counts(
            f"SELECT problem_type, COUNT(*) FROM feedback_ticket {where_tickets} "
            "GROUP BY problem_type"),
        "healthTotal": sql_scalar(f"SELECT COUNT(*) FROM health_event {where_health}"),
        "healthStatus": sql_counts(
            f"SELECT status, COUNT(*) FROM health_event {where_health} GROUP BY status"),
        "healthSource": sql_counts(
            f"SELECT source_module, COUNT(*) FROM health_event {where_health} "
            "GROUP BY source_module"),
        "healthType": sql_counts(
            f"SELECT health_type, COUNT(*) FROM health_event {where_health} GROUP BY health_type"),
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
        ok = (status == 200 and payload.get("code") == 0
              and payload.get("data", {}).get("status") == "SUCCESS")
        if not ok:
            raise RuntimeError(f"report failed status={status} body={raw[:300]!r}")
        report_id = payload["data"]["reportId"]
        docx_path = os.path.join(STORAGE_DIR, report_id + ".docx")
        exists = os.path.exists(docx_path)
        size = os.path.getsize(docx_path) if exists else 0
        rounds.append({"round": i + 1, "reportId": report_id,
                       "durationMs": round(duration_ms, ROUND_PRECISION),
                       "docxExists": exists, "docxBytes": size,
                       "withinThreshold": duration_ms <= REPORT_THRESHOLD_MS})
        last_report_id, last_docx = report_id, docx_path
        if not exists or duration_ms > REPORT_THRESHOLD_MS:
            raise RuntimeError("report export missing or too slow")

    durations = sorted(r["durationMs"] for r in rounds)
    perf_report = {
        "testId": "TN-E-005",
        "mode": "real isolated deployment: governance-service JAR + "
                "MySQL 8.0.26 campus_governance_nfr",
        "ticketCount": expected["ticketTotal"],
        "healthEventCount": expected["healthTotal"],
        "range": {"from": FROM, "to": TO},
        "rounds": ROUNDS,
        "thresholdMs": REPORT_THRESHOLD_MS,
        "avgMs": round(sum(durations) / len(durations), ROUND_PRECISION),
        "p95Ms": durations[max(0, int(len(durations) * 0.95) - 1)],
        "maxMs": durations[-1],
        "passed": durations[-1] <= REPORT_THRESHOLD_MS,
        "details": rounds,
        "generatedAt": datetime.now(timezone.utc).isoformat(),
    }
    os.makedirs(OUTPUT_DIR, exist_ok=True)
    with open(os.path.join(OUTPUT_DIR, "tn-e-005-real.json"), "w", encoding="utf-8") as handle:
        json.dump(perf_report, handle, ensure_ascii=False, indent=2)
    print(f"TN-E-005 real tickets={expected['ticketTotal']} health={expected['healthTotal']} "
          f"durations={[item['durationMs'] for item in rounds]} passed={perf_report['passed']}")

    lines = docx_lines(last_docx)
    with open(last_docx, "rb") as handle:
        docx_bytes = handle.read()
    checks: list[dict] = []
    mismatches: list[str] = []

    def check(item: str, actual: object, expected_value: object) -> None:
        """记录单项对账结果，不一致时加入 mismatches。"""
        match = actual == expected_value
        checks.append({"item": item, "reportValue": actual,
                       "sourceValue": expected_value, "match": match})
        if not match:
            mismatches.append(f"{item}: report={actual} source={expected_value}")

    check("工单总数", value_after(lines, "工单总数："), expected["ticketTotal"])
    check("工单状态分布",
          parse_section_counts(lines, "一、工单统计", "二、健康事件统计", "状态"),
          expected["ticketStatus"])
    check("工单类型分布",
          parse_section_counts(lines, "一、工单统计", "二、健康事件统计", "类型"),
          expected["ticketType"])
    check("已修复工单数", value_after(lines, "已修复工单数："), expected["repaired"])
    check("健康事件总数", value_after(lines, "健康事件总数："), expected["healthTotal"])
    check("健康事件状态分布",
          parse_section_counts(lines, "二、健康事件统计", "三、缺失数据说明", "状态"),
          expected["healthStatus"])
    check("健康事件来源分布",
          parse_section_counts(lines, "二、健康事件统计", "三、缺失数据说明", "来源"),
          expected["healthSource"])
    check("健康事件类型分布",
          parse_section_counts(lines, "二、健康事件统计", "三、缺失数据说明", "类型"),
          expected["healthType"])
    check("无缺失数据说明", "无缺失数据说明" in lines, True)
    check("不编造诊断结论",
          any(l.startswith("诊断结论：") or l.startswith("建议：") for l in lines), False)

    matched = sum(1 for item in checks if item["match"])
    correctness_report = {
        "testId": "TN-E-006",
        "mode": "real DOCX parsed from isolated deployment and reconciled "
                "against MySQL source tables",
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
    with open(os.path.join(OUTPUT_DIR, "tn-e-006-real.json"), "w", encoding="utf-8") as handle:
        json.dump(correctness_report, handle, ensure_ascii=False, indent=2)
    print(f"TN-E-006 real report={last_report_id} checks={len(checks)} matched={matched} "
          f"rate={matched / len(checks)}")
    if mismatches:
        print("MISMATCHES", mismatches, file=sys.stderr)
        sys.exit(1)
    if not perf_report["passed"]:
        sys.exit(1)


if __name__ == "__main__":
    main()
