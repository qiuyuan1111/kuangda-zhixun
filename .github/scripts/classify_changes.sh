#!/usr/bin/env bash
set -euo pipefail

# Usage: classify_changes.sh <changed-files-list> <code-files-output> [github-output-file]
changed_files="$1"
code_files="$2"
github_output="${3:-}"

is_docs() {
  local path="$1"
  case "$path" in
    *.md|*.markdown|*.rst) return 0 ;;
  esac
  case "${path##*/}" in
    README.txt|LICENSE.txt|CHANGELOG.txt|NOTICE.txt|AUTHORS.txt) return 0 ;;
  esac
  return 1
}

: > "$code_files"
while IFS= read -r path || [ -n "$path" ]; do
  [ -n "$path" ] || continue
  if ! is_docs "$path"; then
    printf '%s\n' "$path" >> "$code_files"
  fi
done < "$changed_files"

if [ -n "$github_output" ]; then
  if grep -Eq '^services/(governance|resource|search|seatmap)-service/' "$code_files"; then
    echo "java=true" >> "$github_output"
  else
    echo "java=false" >> "$github_output"
  fi
  if grep -q '^services/monitor-service/' "$code_files"; then
    echo "monitor=true" >> "$github_output"
  else
    echo "monitor=false" >> "$github_output"
  fi
  if grep -q '^frontend/' "$code_files"; then
    echo "frontend=true" >> "$github_output"
  else
    echo "frontend=false" >> "$github_output"
  fi
  if grep -q '^deploy/local/' "$code_files"; then
    echo "local=true" >> "$github_output"
  fi
  if grep -q '^services/governance-service/tools/gap_agent/' "$code_files"; then
    echo "gap_agent=true" >> "$github_output"
  fi
fi
