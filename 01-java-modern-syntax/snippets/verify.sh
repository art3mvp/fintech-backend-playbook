#!/usr/bin/env bash
# Compiles every snippet with javac (JDK 21) and runs each one with the single-file source launcher,
# comparing stdout with the "/* Expected output: ... */" block at the end of the file.
# If Foo.java has a sibling Foo.input.txt, it is piped to stdin.
# Usage: ./verify.sh            (from this directory)
set -u
cd "$(dirname "$0")"
SRC=src/main/java
OUT=$(mktemp -d)

echo "javac --release 21 (all files) ..."
javac --release 21 -Xlint:all -d "$OUT" $(find "$SRC" -name '*.java') > "$OUT/javac.log" 2>&1
status=$?
grep -v '^Picked up' "$OUT/javac.log"
[ $status -eq 0 ] || { echo "COMPILATION FAILED"; exit 1; }

fail=0
for f in $(find "$SRC" -name '*.java' | sort); do
  name=$(basename "$f" .java)
  input="${f%.java}.input.txt"
  if [ -f "$input" ]; then java "$f" < "$input" 2>&1 | grep -v '^Picked up' > "$OUT/actual.txt"
  else java "$f" 2>&1 | grep -v '^Picked up' > "$OUT/actual.txt"; fi
  python3 -c "import sys;s=open(sys.argv[1]).read();open(sys.argv[2],'w').write(s.split('/* Expected output:\n')[1].split('*/')[0])" "$f" "$OUT/expected.txt"
  if cmp -s "$OUT/expected.txt" "$OUT/actual.txt"; then echo "OK    $name"; else
    echo "DIFF  $name"; diff "$OUT/expected.txt" "$OUT/actual.txt" | head -20; fail=1; fi
done
rm -rf "$OUT"
exit $fail
