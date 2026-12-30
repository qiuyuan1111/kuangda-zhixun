#!/usr/bin/env bash
set -euo pipefail

# systemd 前台启动包装：加载 /opt/campus-e/env 并注入演示令牌映射
ROOT=/opt/campus-e
set -a
# shellcheck disable=SC1090
source "$ROOT/env"
set +a

export SPRING_APPLICATION_JSON="$(python3 - "$ROOT" <<'PY'
import json, os, sys
root = sys.argv[1]
env = {}
with open(os.path.join(root, "env"), encoding="utf-8") as f:
    for line in f:
        if "=" in line and not line.startswith("#"):
            k, v = line.strip().split("=", 1)
            env[k] = v
tokens = {}
if env.get("GOVERNANCE_ADMIN_TOKEN"):
    tokens[env["GOVERNANCE_ADMIN_TOKEN"]] = {"role": "GOVERNANCE_ADMIN", "userId": "governor01"}
if env.get("GOVERNANCE_STUDENT_TOKEN"):
    tokens[env["GOVERNANCE_STUDENT_TOKEN"]] = {"role": "STUDENT", "userId": "student01"}
print(json.dumps({"campus": {"governance": {"auth": {"tokens": tokens}}}}, separators=(",", ":")))
PY
)"

exec java ${JAVA_OPTS:--Xmx768m} \
  -Dserver.address=0.0.0.0 \
  -Dserver.port="${SERVER_PORT:-8085}" \
  -Dspring.datasource.username=svc_governance_app \
  -Dspring.datasource.password="${GOVERNANCE_DB_PASSWORD}" \
  -jar "$ROOT/governance-service.jar"
