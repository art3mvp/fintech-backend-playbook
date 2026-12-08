#!/usr/bin/env bash
# PostToolUse hook (matcher: Edit|Write). Formats the edited Java file so formatting never
# appears in review and never costs the agent a turn. Must be fast: it runs after every edit.
set -euo pipefail

input="$(cat)"
file_path="$(jq -r '.tool_input.file_path // empty' <<<"$input")"
[[ "$file_path" != *.java ]] && exit 0
[[ ! -f "$file_path" ]] && exit 0

cd "${CLAUDE_PROJECT_DIR:-.}"
# Spotless can be limited to specific files with -DspotlessFiles (a regex of absolute paths).
# Quote-escape the path for the regex; output is discarded to keep the agent's context clean.
escaped="$(printf '%s' "$file_path" | sed 's/[.[\*^$()+?{|]/\\&/g')"
if ! ./mvnw -q spotless:apply -DspotlessFiles="$escaped" >/dev/null 2>&1; then
  # Non-blocking (exit 1): the edit stays, the user sees a warning; CI will still enforce format.
  echo "format-java: spotless failed for $file_path (check the build)" >&2
  exit 1
fi
exit 0
