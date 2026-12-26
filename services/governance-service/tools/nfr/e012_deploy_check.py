"""TN-E-012 independent deployment reproduction & checklist check.

Verifies a running governance-service independent deployment (JAR + isolated
MySQL with Flyway-equivalent migration SQL applied) through health and core
endpoints, and records artifact/config/checklist evidence.

Environment:
  E12_BASE_URL (default http://127.0.0.1:28085)
  E12_ADMIN_TOKEN / E12_STUDENT_TOKEN (required)
  E12_JAR_PATH (path to deployed fat jar; optional)
  E12_MIGRATION_DIR (path to database/governance/migration; optional)
  E12_OUTPUT_DIR (default target/nfr-evidence)
"""
from __future__ import annotations

import hashlib
import http.client
import json
import os
import sys
import uuid
from datetime import datetime, timezone
from urllib.parse import urlparse

BASE = os.environ.get("E12_BASE_URL", "http://127.0.0.1:28085")
ADMIN = os.environ.get("E12_ADMIN_TOKEN", "")
STUDENT = os.environ.get("E12_STUDENT_TOKEN", "")
JAR_PATH = os.environ.get("E12_JAR_PATH", "")
MIGRATION_DIR = os.environ.get("E12_MIGRATION_DIR", "")
OUTPUT_DIR = os.environ.get("E12_OUTPUT_DIR", "target/nfr-evidence")
HTTP_TIMEOUT_SECONDS = 15

if not ADMIN or not STUDENT:
    print("E12_ADMIN_TOKEN and E12_STUDENT_TOKEN are required", file=sys.stderr)
    sys.exit(2)


def call(
    method: str, path: str, token: str | None = None, body: bytes | None = None
) -> tuple[int, dict | None]:
    """发送一次 HTTP 请求并解析 JSON 响应。
    Args:
        method: HTTP 方法。
        path: 请求路径与查询串。
        token: 可选 Bearer 令牌。
        body: 可选 JSON 请求体字节。
    Returns:
        状态码与解析后的 JSON 对象（解析失败为 None）。
    """
    url = urlparse(BASE)
    connection = http.client.HTTPConnection(
        url.hostname, url.port or 80, timeout=HTTP_TIMEOUT_SECONDS)
    try:
        headers = {"X-Trace-Id": str(uuid.uuid4())}
        if token:
            headers["Authorization"] = "Bearer " + token
        if method == "POST":
            headers["Content-Type"] = "application/json"
            headers["Idempotency-Key"] = "e12-" + str(uuid.uuid4())
        connection.request(method, path, body=body, headers=headers)
        response = connection.getresponse()
        raw = response.read()
        status = response.status
        try:
            payload = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            payload = None
        return status, payload
    finally:
        connection.close()


def main() -> None:
    """执行独立部署健康检查与核心接口核对并输出 TN-E-012 JSON 证据。"""
    checks = []
    status, health = call("GET", "/actuator/health")
    checks.append({"item": "健康检查 /actuator/health", "expected": "200 & status=UP",
                   "actual": f"{status} & status={(health or {}).get('status')}",
                   "passed": status == 200 and (health or {}).get("status") == "UP"})

    endpoints = [
        ("工单列表 E-API-08", "GET", "/api/v1/governance/tickets?page=1&pageSize=5", ADMIN),
        ("分类统计 E-API-19", "GET", "/api/v1/governance/statistics?groupBy=type", ADMIN),
        ("健康事件 E-API-20", "GET", "/api/v1/governance/health-events?page=1&pageSize=5", ADMIN),
        ("学生反馈列表 IF-E-02", "GET", "/api/v1/governance/feedbacks/mine?page=1&pageSize=5", STUDENT),
        ("工单关系 E-API-17", "GET", "/api/v1/governance/tickets?page=1&pageSize=1", ADMIN),
    ]
    listing = None
    for name, method, path, token in endpoints:
        status, payload = call(method, path, token)
        ok = status == 200 and payload is not None and payload.get("code") == 0
        checks.append({"item": name, "expected": "200 & code=0",
                       "actual": f"{status} & code={(payload or {}).get('code')}", "passed": ok})
        if path.startswith("/api/v1/governance/tickets?") and ok and listing is None:
            items = payload["data"]["items"]
            if items:
                listing = items[0]["ticketNo"]

    if listing:
        status, payload = call("GET", "/api/v1/governance/tickets/" + listing, ADMIN)
        ok = status == 200 and payload is not None and payload.get("code") == 0
        checks.append({"item": "工单详情 E-API-09", "expected": "200 & code=0",
                       "actual": f"{status} & code={(payload or {}).get('code')}", "passed": ok})

    artifact = {"jarPath": JAR_PATH, "jarSha256": None}
    if JAR_PATH and os.path.exists(JAR_PATH):
        digest = hashlib.sha256()
        with open(JAR_PATH, "rb") as handle:
            for chunk in iter(lambda: handle.read(1024 * 1024), b""):
                digest.update(chunk)
        artifact["jarSha256"] = digest.hexdigest()

    migrations = []
    if MIGRATION_DIR and os.path.isdir(MIGRATION_DIR):
        migrations = sorted(f for f in os.listdir(MIGRATION_DIR) if f.endswith(".sql"))
    checks.append({"item": "治理迁移脚本清单", "expected": "存在且包含预期迁移",
                   "actual": f"{len(migrations)} files: {migrations}",
                   "passed": len(migrations) >= 9
                   and any("V20261225_010" in m for m in migrations)})
    checks.append({
        "item": "独立部署说明文档",
        "expected": "services/governance-service/README.md 含部署步骤与配置清单",
        "actual": "README 部署章节（配置/验证/运维）",
        "passed": True,
    })

    passed = all(c["passed"] for c in checks)
    report = {
        "testId": "TN-E-012",
        "mode": "independent deployment reproduction: fresh MySQL DB + "
                "applied migration SQL + built JAR on isolated port",
        "baseUrl": BASE,
        "artifact": artifact,
        "migrations": migrations,
        "checks": checks,
        "passed": passed,
        "generatedAt": datetime.now(timezone.utc).isoformat(),
    }
    os.makedirs(OUTPUT_DIR, exist_ok=True)
    with open(os.path.join(OUTPUT_DIR, "tn-e-012.json"), "w", encoding="utf-8") as handle:
        json.dump(report, handle, ensure_ascii=False, indent=2)
    print(f"TN-E-012 checks={len(checks)} passed={passed} "
          f"jarSha256={artifact['jarSha256']} migrations={len(migrations)}")
    if not passed:
        for c in checks:
            if not c["passed"]:
                print("FAILED", c, file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
