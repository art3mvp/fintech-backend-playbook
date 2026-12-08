# 06 · Group raw venue symbols by canonical ticker

| Difficulty | Pattern | Target time |
|---|---|---|
| Easy | Grouping by a canonical key (the "group anagrams" idea) | 15 min |

## Problem

`pricing-service` receives symbols from several data vendors, each with its own spelling of the same
instrument. Group the raw symbols by a canonical ticker, using these rules in order:

1. Trim whitespace and upper-case (locale-independent).
2. If there is a space, keep only the part before it (`"AAPL US"` → `AAPL`).
3. If the text ends in `.` + a venue suffix from `{O, OQ, N, L, DE, AS}`, drop it (`"VOD.L"` → `VOD`).
4. Normalise share-class separators `/` and `-` to `.` (`"BRK/B"` → `BRK.B`).

Return the groups sorted by canonical ticker; inside a group keep the input order.

```java
Map<String, List<String>> group(List<String> rawSymbols)
```

## Examples

Input: `"aapl.oq", "AAPL US", " aapl ", "BRK/B", "brk-b us", "BRK.B", "VOD.L", "vod ln", "MSFT"`

```
AAPL  -> "aapl.oq", "AAPL US", " aapl "
BRK.B -> "BRK/B", "brk-b us", "BRK.B"
MSFT  -> "MSFT"
VOD   -> "VOD.L", "vod ln"
```

## Constraints

- Up to 10^5 symbols, each up to 20 characters.

## Hints

<details><summary>Hint 1</summary>
If two values belong together, there is a function that maps both to the same key. Write that function first
and test it alone.
</details>

<details><summary>Hint 2</summary>
`Collectors.groupingBy(classifier, TreeMap::new, Collectors.toList())` gives sorted keys and keeps encounter order.
</details>

## Approach

Write `normalise(String)` as a pure function, then `groupingBy(normalise)`. This is exactly the shape of
"group anagrams" (key = sorted letters): the only real work is choosing the canonical key.

Use `toUpperCase(Locale.ROOT)`: with a Turkish default locale `"i".toUpperCase()` produces a dotted capital I
and the grouping silently breaks.

## Complexity

- Time O(n · L) for n symbols of length L (plus O(g log g) for the sorted map), space O(n · L).

## Edge cases to say out loud

- `.L` is a venue in our rule set, so a real share class "L" would be stripped: the rule is ambiguous. In
  production you resolve symbols against reference data (ISIN / FIGI), not with string rules.
- Empty string after trimming: decide whether to reject it or group it under `""`.
- Dot at position 0 (`".L"`) is not treated as a suffix (`dot > 0`).

## Follow-up questions

- **How would you do this properly?** Map vendor symbol + venue (MIC) to an internal `instrumentId` / ISIN in a
  reference-data service; string rules are only a fallback.
- **Two vendors disagree on what a symbol means?** Keep a mapping table with a source and validity period, and
  alert on conflicts rather than guessing.
- **10^9 symbols?** Same function, distributed: it is a group-by-key, so map-reduce (or a Kafka Streams
  `groupByKey`) with the canonical ticker as the key.
- **Why not regex?** You can (`^([A-Z.]+?)(\.(O|OQ|N|L|DE|AS))?$`), but in an interview simple string operations
  are faster to write correctly and easier to explain.

## Expected output of `main`

```text
Example 1:
  AAPL -> ["aapl.oq", "AAPL US", " aapl "]
  BRK.B -> ["BRK/B", "brk-b us", "BRK.B"]
  MSFT -> ["MSFT"]
  VOD -> ["VOD.L", "vod ln"]
```
