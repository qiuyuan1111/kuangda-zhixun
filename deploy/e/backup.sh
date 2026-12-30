#!/usr/bin/env bash
set -euo pipefail
ROOT=/opt/campus-e
TS=$(date -u +%Y%m%dT%H%M%SZ)
OUT="$ROOT/backup/campus_governance-${TS}.sql.gz"
mkdir -p "$ROOT/backup"
mysqldump --default-character-set=utf8mb4 --single-transaction --routines --triggers campus_governance | gzip > "$OUT"
echo "BACKUP=$OUT"
