#!/usr/bin/env bash
# Stop hook. Before the agent declares "done", run the fast unit tests if code changed.
# If they fail, block the stop and give the agent the failing tests as the reason, so it keeps
# working. stop_hook_active=true means we already blocked once in this chain: let it stop to
# avoid an endless loop (the human will see the red build).
set -euo pipefail

input="$(cat)"
if [[ "$(jq -r '.stop_hook_active // false' <<<"$input")" == "true" ]]; then
  exit 0
fi

cd "${CLAUDE_PROJECT_DIR:-.}"

# Nothing changed in source or tests -> nothing to verify (e.g. a question-only session)
if git diff --quiet HEAD -- src/ 2>/dev/null && [[ -z "$(git ls-files --others --exclude-standard src/)" ]]; then
  exit 0
fi

log="$(mktemp)"
if ./mvnw -q test >"$log" 2>&1; then
  rm -f "$log"
  exit 0
fi

# Keep the feedback small: failing test names and first assertion lines only.
summary="$(grep -E 'Tests run:.*Fail|FAIL|ERROR\]|expected|but was' "$log" | head -n 30)"
rm -f "$log"
jq -n --arg r "Unit tests are failing. Fix them before finishing (do not weaken assertions; if a test contradicts the spec, stop and explain):
$summary" '{decision: "block", reason: $r}'
exit 0
