#!/usr/bin/env bash
set -euo pipefail

ROOT=/opt/campus-e
PID_FILE="$ROOT/governance-service.pid"
BACKUP_DIR="$ROOT/backup"
mkdir -p "$BACKUP_DIR"

if [ -f "$PID_FILE" ]; then
  PID=$(cat "$PID_FILE")
  if kill -0 "$PID" 2>/dev/null; then
    kill "$PID"
    for _ in $(seq 1 30); do
      kill -0 "$PID" 2>/dev/null || break
      sleep 1
    done
    kill -9 "$PID" 2>/dev/null || true
  fi
  rm -f "$PID_FILE"
fi

if [ -f "$ROOT/governance-service.jar" ]; then
  TS=$(date -u +%Y%m%dT%H%M%SZ)
  cp "$ROOT/governance-service.jar" "$BACKUP_DIR/governance-service-${TS}.jar"
  echo "BACKUP=$BACKUP_DIR/governance-service-${TS}.jar"
fi

if [ -n "${ROLLBACK_JAR:-}" ] && [ -f "$ROLLBACK_JAR" ]; then
  cp "$ROLLBACK_JAR" "$ROOT/governance-service.jar"
  echo "RESTORED=$ROLLBACK_JAR"
fi

if [ "${E_DEPLOY_START:-true}" = "true" ]; then
  "$ROOT/deploy.sh"
fi
