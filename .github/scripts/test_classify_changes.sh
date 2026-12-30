#!/usr/bin/env bash
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

assert_case() {
  local name="$1" files="$2" expected="$3" expected_code="$4"
  local changed="$tmp_dir/$name.changed"
  local code="$tmp_dir/$name.code"
  local output="$tmp_dir/$name.outputs"
  printf '%s\n' "$files" > "$changed"
  : > "$output"
  bash "$script_dir/classify_changes.sh" "$changed" "$code" "$output"
  local actual
  local actual_code
  actual="$(sort "$output" | tr '\n' ',' | sed 's/,$//')"
  actual_code="$(sort "$code" | tr '\n' ',' | sed 's/,$//')"
  if [ "$actual" != "$expected" ] || [ "$actual_code" != "$expected_code" ]; then
    echo "FAIL: $name"
    echo "  expected modules: [$expected], got [$actual]"
    echo "  expected code files: [$expected_code], got [$actual_code]"
    exit 1
  fi
  echo "PASS: $name -> modules [$actual], code files [$actual_code]"
}

assert_case "readme-only" \
  "services/monitor-service/README.md" \
  "frontend=false,java=false,monitor=false" \
  ""

assert_case "requirements-txt" \
  "services/monitor-service/requirements.txt" \
  "frontend=false,java=false,monitor=true" \
  "services/monitor-service/requirements.txt"

assert_case "requirements-test-txt" \
  "services/monitor-service/requirements-test.txt" \
  "frontend=false,java=false,monitor=true" \
  "services/monitor-service/requirements-test.txt"

assert_case "docs-txt" \
  "services/monitor-service/README.txt" \
  "frontend=false,java=false,monitor=false" \
  ""

assert_case "java-code" \
  "services/governance-service/src/main/java/App.java" \
  "frontend=false,java=true,monitor=false" \
  "services/governance-service/src/main/java/App.java"

assert_case "frontend-code" \
  "frontend/src/App.vue" \
  "frontend=true,java=false,monitor=false" \
  "frontend/src/App.vue"

assert_case "deploy-local"   "deploy/local/run.py"   "frontend=false,java=false,local=true,monitor=false"   "deploy/local/run.py"

assert_case "gap-agent-code" \
  "services/governance-service/tools/gap_agent/gap_agent/cli.py" \
  "frontend=false,gap_agent=true,java=true,monitor=false" \
  "services/governance-service/tools/gap_agent/gap_agent/cli.py"
