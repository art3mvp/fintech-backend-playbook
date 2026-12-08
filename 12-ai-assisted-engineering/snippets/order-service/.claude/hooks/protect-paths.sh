#!/usr/bin/env bash
# PreToolUse hook (matcher: Edit|Write). Blocks edits to protected paths.
# Input: JSON on stdin with tool_input.file_path. Exit 2 = block; stderr is fed back to the agent.
# Note: this does not stop the same change via Bash (sed, echo >); pair it with permission deny
# rules, the sandbox and a CI check (migration checksums vs main, CODEOWNERS).
set -euo pipefail

input="$(cat)"
file_path="$(jq -r '.tool_input.file_path // empty' <<<"$input")"
[[ -z "$file_path" ]] && exit 0

project_dir="${CLAUDE_PROJECT_DIR:-$(pwd)}"
# Make the path relative to the project root for matching
rel_path="${file_path#"$project_dir"/}"

block() {
  echo "Blocked by protect-paths hook: $rel_path - $1" >&2
  exit 2
}

case "$rel_path" in
  .env|*.env|*/.env|*/secrets/*|*.pem|*.key|*.p12|*.jks)
    block "secrets and key material must never be edited by an agent." ;;
  .github/workflows/*|Jenkinsfile|.gitlab-ci.yml)
    block "CI pipeline changes need a human author and platform-team review (CODEOWNERS)." ;;
  .claude/hooks/*|.claude/settings.json)
    block "agent guardrails are changed by humans only." ;;
esac

# Flyway: new migration files are fine; changing one that already exists on main is not,
# because Flyway checksums would fail in every environment where it already ran.
if [[ "$rel_path" == src/main/resources/db/migration/V*.sql ]]; then
  if git -C "$project_dir" cat-file -e "origin/main:$rel_path" 2>/dev/null; then
    block "this migration is already on main. Create a new versioned migration instead (skill: write-flyway-migration)."
  fi
fi

exit 0
