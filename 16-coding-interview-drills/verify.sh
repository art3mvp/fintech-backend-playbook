#!/usr/bin/env bash
# Compiles every problems/*/Solution.java with javac (JDK 21), runs it, and compares the output with the
# "## Expected output of `main`" block of the problem's README.md. Each problem compiles into its own
# temporary output directory, so the package-less `Solution` classes never clash.
#
# Usage: ./verify.sh            (all problems)
#        ./verify.sh 24         (only problems whose directory starts with 24)
set -uo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
BUILD="$(mktemp -d)"
trap 'rm -rf "$BUILD"' EXIT
filter="${1:-}"
pass=0
fail=0

for dir in "$ROOT"/problems/${filter}*/; do
  name="$(basename "$dir")"
  out="$BUILD/$name"
  mkdir -p "$out"
  if ! javac --release 21 -Xlint:all -Werror -d "$out" "$dir/Solution.java" 2> "$out/javac.log"; then
    echo "FAIL $name (compile)"; grep -v '^Picked up' "$out/javac.log"; fail=$((fail + 1)); continue
  fi
  actual="$(timeout 120 java -cp "$out" Solution 2>&1 | grep -v '^Picked up')"
  # Text between the first ```text fence after the heading and the closing ```
  expected="$(awk '/^## Expected output of `main`/{f=1; next} f && /^```text/{p=1; next} p && /^```/{exit} p' "$dir/README.md")"
  if [[ "$actual" == "$expected" ]]; then
    echo "PASS $name"; pass=$((pass + 1))
  else
    echo "FAIL $name (output differs)"
    diff <(echo "$expected") <(echo "$actual") | sed 's/^/    /'
    fail=$((fail + 1))
  fi
done

echo "passed=$pass failed=$fail"
[[ $fail -eq 0 ]]
