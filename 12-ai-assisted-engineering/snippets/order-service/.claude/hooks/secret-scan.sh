#!/usr/bin/env bash
# PostToolUse hook (matcher: Edit|Write). Scans the edited file for secrets.
# Prefers gitleaks (if installed); falls back to a few high-signal regexes.
# Exit 2 after PostToolUse cannot undo the write, but it feeds the message back so the agent
# removes the secret immediately; the pre-commit hook and CI secret scanning are the real gates.
set -euo pipefail

input="$(cat)"
file_path="$(jq -r '.tool_input.file_path // empty' <<<"$input")"
[[ -z "$file_path" || ! -f "$file_path" ]] && exit 0

report() {
  echo "secret-scan: possible secret in $file_path ($1). Remove it, use a placeholder or an environment variable / secrets manager reference. Never commit real credentials." >&2
  exit 2
}

if command -v gitleaks >/dev/null 2>&1; then
  # Check the gitleaks docs for the current CLI: subcommands have changed between major versions.
  if ! gitleaks dir --no-banner --redact "$file_path" >/dev/null 2>&1; then
    report "gitleaks finding"
  fi
  exit 0
fi

# Fallback patterns: AWS access key id, private key block, generic password/secret assignment,
# JDBC URL with inline password, bearer tokens.
patterns=(
  'AKIA[0-9A-Z]{16}'
  '-----BEGIN (RSA |EC |OPENSSH |)PRIVATE KEY-----'
  '(password|passwd|secret|api[_-]?key|token)[[:space:]]*[:=][[:space:]]*["'"'"'][^"'"'"'$\{]{8,}["'"'"']'
  'jdbc:[a-z]+://[^[:space:]]*password=[^&[:space:]$\{]+'
  '[Bb]earer[[:space:]]+[A-Za-z0-9._~+/-]{20,}'
)
for p in "${patterns[@]}"; do
  if grep -Eiq -- "$p" "$file_path"; then
    report "pattern: ${p:0:30}..."
  fi
done
exit 0
