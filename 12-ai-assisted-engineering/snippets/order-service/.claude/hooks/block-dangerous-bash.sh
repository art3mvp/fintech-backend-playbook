#!/usr/bin/env bash
# PreToolUse hook (matcher: Bash). Denies destructive or exfiltrating shell commands.
# Uses structured JSON output (permissionDecision) instead of exit 2 so the reason is explicit.
# This is a guard rail, not a security boundary: pattern matching on shell strings can be evaded.
# The real boundaries are the sandbox, permission deny rules, and no credentials on the machine.
set -euo pipefail

input="$(cat)"
cmd="$(jq -r '.tool_input.command // empty' <<<"$input")"
[[ -z "$cmd" ]] && exit 0

deny() {
  jq -n --arg reason "$1" '{
    hookSpecificOutput: {
      hookEventName: "PreToolUse",
      permissionDecision: "deny",
      permissionDecisionReason: $reason
    }
  }'
  exit 0
}

# Patterns are bash regexes matched against the whole command string
declare -A rules=(
  ['git[[:space:]]+push']="Agents never push. Commit locally; a human pushes and opens the PR."
  ['git[[:space:]]+reset[[:space:]]+--hard']="Destructive git operation; ask the human."
  ['git[[:space:]]+clean[[:space:]]+-[a-z]*f']="Destructive git operation; ask the human."
  ['rm[[:space:]]+-[a-zA-Z]*r[a-zA-Z]*f?[[:space:]]+(/|~|\$HOME)([[:space:]]|$)']="Recursive delete of a root/home path."
  ['(curl|wget)[^|]*\|[[:space:]]*(ba|z)?sh']="Piping a download into a shell is never allowed."
  ['kubectl.*(prod|production)']="No access to production clusters from an agent session."
  ['(aws|gcloud|az)[[:space:]].*--profile[[:space:]]+[a-z-]*prod']="No production cloud profiles from an agent session."
  ['(mvn|mvnw|gradle).*-Dmaven\.repo\.remote|--settings[[:space:]]+/tmp']="Dependencies resolve only through the internal registry."
  ['flyway[[:space:]]+(clean|repair)']="flyway clean/repair is never run by an agent."
)

for pattern in "${!rules[@]}"; do
  if [[ "$cmd" =~ $pattern ]]; then
    deny "${rules[$pattern]}"
  fi
done

exit 0
