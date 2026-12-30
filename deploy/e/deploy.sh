#!/usr/bin/env bash
set -euo pipefail

# E module standalone deployment (Huawei Cloud ECS, Ubuntu 22.04, JDK 21 + MySQL 8)
ROOT=/opt/campus-e
ENV_FILE="$ROOT/env"
JAR="$ROOT/governance-service.jar"
MIGRATION_DIR="$ROOT/migration"
BACKUP_DIR="$ROOT/backup"
LOG="$ROOT/logs/governance-service.log"
PORT=${SERVER_PORT:-8085}

if [ ! -f "$ENV_FILE" ]; then
  echo "missing $ENV_FILE" >&2
  exit 2
fi
set -a
# shellcheck disable=SC1090
source "$ENV_FILE"
set +a

mkdir -p "$BACKUP_DIR" "$ROOT/logs"

if ! command -v mysql >/dev/null 2>&1; then
  echo "mysql client not installed" >&2
  exit 2
fi
if ! systemctl is-active --quiet mysql; then
  systemctl enable --now mysql
fi

DB_PASS="${GOVERNANCE_DB_PASSWORD:?GOVERNANCE_DB_PASSWORD required}"
MYSQL_ROOT=(mysql --default-character-set=utf8mb4 -uroot)

"${MYSQL_ROOT[@]}" -e "CREATE DATABASE IF NOT EXISTS campus_governance CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;"
"${MYSQL_ROOT[@]}" -e "CREATE USER IF NOT EXISTS 'svc_governance_app'@'%' IDENTIFIED BY '${DB_PASS}'; GRANT SELECT,INSERT,UPDATE,DELETE ON campus_governance.* TO 'svc_governance_app'@'%'; FLUSH PRIVILEGES;"

for f in "$MIGRATION_DIR"/V*.sql; do
  if ! "${MYSQL_ROOT[@]}" campus_governance < "$f" 2>/tmp/e_migrate_err; then
    if grep -qE "ERROR (1050|1061|1060)" /tmp/e_migrate_err; then
      echo "SKIP_APPLIED $(basename "$f")"
    else
      cat /tmp/e_migrate_err >&2
      exit 1
    fi
  else
    echo "APPLIED $(basename "$f")"
  fi
done

if [ -f "$ROOT/testdata/demo_seed_governance.sql" ] && [ "${E_DEPLOY_SEED:-false}" = "true" ]; then
  "${MYSQL_ROOT[@]}" campus_governance < "$ROOT/testdata/demo_seed_governance.sql"
fi

SPRING_APPLICATION_JSON=$(python3 - "$ROOT" <<'PY'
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
)
export SPRING_APPLICATION_JSON

JAVA_OPTS="${JAVA_OPTS:--Xmx768m}"
nohup java $JAVA_OPTS \
  -Dserver.address=0.0.0.0 \
  -Dserver.port="$PORT" \
  -Dspring.datasource.username=svc_governance_app \
  -Dspring.datasource.password="$DB_PASS" \
  -jar "$JAR" >>"$LOG" 2>&1 &
echo $! > "$ROOT/governance-service.pid"

for i in $(seq 1 60); do
  if curl -fsS "http://127.0.0.1:${PORT}/actuator/health" | grep -q '"status":"UP"'; then
    echo "E_SERVICE_UP port=${PORT} pid=$(cat "$ROOT/governance-service.pid")"
    exit 0
  fi
  sleep 2
done
echo "health check timed out; see $LOG" >&2
exit 1
