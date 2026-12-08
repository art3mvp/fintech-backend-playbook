# HackerRank live coding: I/O, traps and how to run the session

> Snippets: [FastIoTemplate.java](snippets/src/main/java/com/acme/invest/syntax/io/FastIoTemplate.java) (+ [input](snippets/src/main/java/com/acme/invest/syntax/io/FastIoTemplate.input.txt)),
> [ScannerTemplate.java](snippets/src/main/java/com/acme/invest/syntax/io/ScannerTemplate.java) (+ [input](snippets/src/main/java/com/acme/invest/syntax/io/ScannerTemplate.input.txt)),
> [InterviewTrapsDemo.java](snippets/src/main/java/com/acme/invest/syntax/io/InterviewTrapsDemo.java).

## 1. Environment facts to check in the first minute

- **Language dropdown**: HackerRank's execution-environment page lists several Java entries (Java 7, 8, 15, 17 and 21, OpenJDK 21.0.x at the time of writing, with a 4 s time limit per test for Java). Pick **Java 21** explicitly or records, `var`-heavy code and pattern switches fail to compile. Re-check the page if in doubt: versions change.
- **Stub shape**: many problems give a `Result` class with a method to complete plus a `Solution.main` that reads input and writes output (often to the file in the `OUTPUT_PATH` environment variable). **Don't rewrite their main**; implement the method. If you get an empty editor, write `public class Solution { public static void main(String[] args) ... }` with **no `package` line**.
- **Imports**: the stub imports a lot (`java.io.*`, `java.util.*`, `java.util.stream.*`). Add `import java.math.*;` for `BigDecimal` and `import static java.util.stream.Collectors.*;` if you want short collectors.
- **Run often**: use "Run code" against the sample after each meaningful step; add your own custom input for edge cases (empty, one element, duplicates, large numbers).

## 2. Reading input

### BufferedReader + StringTokenizer (default choice)

```java
BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
PrintWriter out = new PrintWriter(new BufferedWriter(new OutputStreamWriter(System.out)));
int n = Integer.parseInt(in.readLine().trim());
for (int i = 0; i < n; i++) {
    StringTokenizer st = new StringTokenizer(in.readLine());
    String account = st.nextToken();
    long qty = Long.parseLong(st.nextToken());
    BigDecimal price = new BigDecimal(st.nextToken());
}
out.flush();                                   // or out.close(); without it, output may be empty
```

- Fast (no regex), handles any whitespace between tokens, explicit about line structure.
- `readLine()` returns `null` at EOF: `while ((line = in.readLine()) != null)`.
- `in.lines()` gives a `Stream<String>` of the remaining lines: `in.lines().map(String::trim).filter(s -> !s.isEmpty())...`.
- A whole line of ints: `Arrays.stream(in.readLine().trim().split("\\s+")).mapToInt(Integer::parseInt).toArray()`.

### Scanner (convenient, slower)

```java
Scanner sc = new Scanner(System.in);
int n = sc.nextInt();
long[] q = new long[n];
for (int i = 0; i < n; i++) q[i] = sc.nextLong();
sc.nextLine();                          // TRAP: consume the rest of the current line before reading a full line
String label = sc.nextLine();
while (sc.hasNext()) { ... }            // read until EOF
```

- `nextInt()`/`next()` leave the newline; the next `nextLine()` returns `""`. Always consume it.
- `nextDouble`/`nextBigDecimal` are locale-sensitive (`1,5` vs `1.5`); `useLocale(Locale.ROOT)` if in doubt.
- Fine up to around 10^5 tokens; for big inputs BufferedReader is noticeably faster.

### Output

- Build output in a `StringBuilder` or `PrintWriter`; avoid thousands of `System.out.println` calls (each may flush).
- Print exactly the expected format: trailing spaces, `toPlainString()` for BigDecimal, `String.format("%.2f", ...)` only for doubles (it rounds HALF_UP).

## 3. Traps (all reproduced in InterviewTrapsDemo)

| Trap | Example | Fix |
|---|---|---|
| int overflow | `50_000 * 50_000` → `-1794967296` | `(long) a * b`; `Math.multiplyExact`/`addExact` to fail loudly |
| widening too late | `long x = a * b;` (int multiply first) | cast one operand before multiplying |
| midpoint overflow | `(lo + hi) / 2` | `lo + (hi - lo) / 2` or `(lo + hi) >>> 1` |
| `Math.abs(Integer.MIN_VALUE)` | still negative | use `long`, or `Math.absExact` |
| `==` on `Integer`/`Long` | `128 == 128` is `false` for boxed values (cache is −128..127) | `.equals`, or unbox to primitives |
| `Long.equals(Integer)` | `Long.valueOf(5).equals(5)` → `false` | same types on both sides |
| unboxing null | `long q = map.get("missing");` → NPE | `getOrDefault(k, 0L)` |
| ternary unboxing | `int v = cond ? nullableInteger : 0;` → NPE | keep both branches `Integer`, or null-check |
| `==` on `String` | `"BUY" == new String("BUY")` → `false` | `"BUY".equals(s)` (null-safe order) or an enum |
| integer division | `7 / 2` → `3`, `-7 / 2` → `-3` | `(double) a / b`; `Math.floorDiv` |
| negative modulo | `-7 % 3` → `-1` | `Math.floorMod(-7, 3)` → `2` (circular buffers, day-of-week) |
| char arithmetic | `'7' + 1` → `56` | `'7' - '0'` → `7`; `(char) ('A' + 2)` → `C` |
| `parseInt(" 42")` | `NumberFormatException` | `trim()`/`strip()` first |
| `split` regex | `"187.50".split(".")` → empty array | `split("\\.")`; `split("\\s+")` after `strip()` |
| `split` drops trailing empties | `"a,,b,".split(",")` → `[a, , b]` | `split(",", -1)` keeps them |
| printing arrays | `println(arr)` → `[I@1b6d3586` | `Arrays.toString`, `Arrays.deepToString` |
| array equality | `a.equals(b)` is identity | `Arrays.equals(a, b)` |
| `Arrays.asList(int[])` | a `List<int[]>` of size 1 | `Arrays.stream(arr).boxed().toList()` |
| sorting desc with comparator | `Arrays.sort(int[], cmp)` doesn't exist | `Integer[]` or sort ascending and read backwards |
| `list.remove(0)` on `List<Integer>` | removes **index** 0 | `remove(Integer.valueOf(0))` to remove the value |
| comparator by subtraction | `(a, b) -> a - b` overflows | `Integer.compare(a, b)` |
| String concat in loops | `s += x` → O(n²) | `StringBuilder` |

Limits to remember: `int` max ≈ 2.1 × 10^9, `long` max ≈ 9.2 × 10^18. Quantity × price in cents for retail sizes fits a `long`, not an `int`.

## 4. How to run the 45-60 minutes

1. **Restate the problem** in your own words, with the domain (orders, trades, positions). Ask about: input size, duplicates, empty input, sorting/tie-breaking of output, rounding rules, currencies.
2. **Work an example by hand** from the sample: say what output you expect and why.
3. **State the approach and complexity before coding**: "group trades by account with a HashMap, O(n); then sort the k accounts, O(k log k)".
4. **Model first**: one or two records (`Trade`, `PositionKey`), an enum for `Side`. Parsing in its own method, logic in a pure `solve(...)` method.
5. **Code the straightforward version** with streams where they fit; keep lambdas short; name things.
6. **Run the sample early**, then edge cases: empty list, single trade, all sells, duplicate ids, large quantities (overflow), ties in sorting.
7. **Narrate trade-offs**: why `TreeMap` (sorted output), why `long`, why `BigDecimal` + `HALF_EVEN`, why a loop for the running balance.
8. **If stuck**: write the brute force, get it passing, then optimise. A working O(n²) beats a broken O(n).
9. **Leave 5 minutes** to clean up names, remove debug prints, and explain what you'd add for production (validation, tests, logging, idempotency).

## 5. Interview questions about this

1. **Why BufferedReader over Scanner?** Scanner tokenises with regex and is much slower on large inputs; BufferedReader reads lines in bulk and `StringTokenizer`/`split` is cheap. Scanner is fine for small inputs and is more convenient for mixed types.
2. **Your output is empty but the logic is right. Why?** The `PrintWriter`/`BufferedWriter` wasn't flushed or closed before `main` returned.
3. **`Integer a = 1000, b = 1000; a == b`?** `false`: different boxed objects outside the −128..127 cache. Use `equals` or primitives.
4. **How do you sum 10^5 quantities up to 10^9 each?** In a `long` (up to 10^14 fits); in an `int` it overflows silently.
