#!/usr/bin/env bash
# Prints the path of the next Flyway migration file, e.g.
#   src/main/resources/db/migration/V13__add_order_expiry.sql
# Deterministic work like this belongs in a script, not in the model's head: models miscount,
# and two parallel branches picking the same number is a real failure mode (also checked in CI).
# Usage: next-migration-version.sh "add order expiry"
set -euo pipefail

if [[ $# -ne 1 || -z "$1" ]]; then
  echo "usage: $0 \"short description\"" >&2
  exit 1
fi

root="$(git rev-parse --show-toplevel)"
dir="$root/src/main/resources/db/migration"
mkdir -p "$dir"

# Highest existing integer version among V<N>__*.sql files, considering local files and origin/main
# so we do not reuse a number that was merged after this branch was created.
local_max="$(find "$dir" -maxdepth 1 -name 'V*__*.sql' -printf '%f\n' \
  | sed -E 's/^V([0-9]+)__.*/\1/' | sort -n | tail -n 1)"
main_max="$(git -C "$root" ls-tree --name-only origin/main -- src/main/resources/db/migration/ 2>/dev/null \
  | xargs -r -n1 basename | grep -E '^V[0-9]+__.*\.sql$' \
  | sed -E 's/^V([0-9]+)__.*/\1/' | sort -n | tail -n 1 || true)"

max="${local_max:-0}"
if [[ -n "${main_max:-}" && "$main_max" -gt "$max" ]]; then
  max="$main_max"
fi
next=$((max + 1))

# Description -> snake_case, ASCII only, max 60 chars
slug="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]' | sed -E 's/[^a-z0-9]+/_/g; s/^_+|_+$//g' | cut -c1-60)"
[[ -z "$slug" ]] && { echo "description produced an empty name" >&2; exit 1; }

echo "src/main/resources/db/migration/V${next}__${slug}.sql"
