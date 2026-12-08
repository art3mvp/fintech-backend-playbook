# 19 · Parse and validate a FIX-like order message

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | String parsing + validation that collects all errors | 25-30 min |

## Problem

An institutional gateway sends new orders in a simplified FIX format: `tag=value` fields separated by `|`
(real FIX uses the SOH character `\u0001`). Parse a `NewOrderSingle` and validate it.

| Tag | Meaning | Rule |
|---|---|---|
| 35 | MsgType | must be `D` |
| 11 | ClOrdID | required |
| 55 | Symbol | required |
| 54 | Side | `1` = BUY, `2` = SELL |
| 38 | OrderQty | positive integer |
| 40 | OrdType | `1` = MARKET, `2` = LIMIT |
| 44 | Price | required and positive for LIMIT; not allowed for MARKET |

Rules for the result:

- **Structural errors** (a field without `=` or with a non-numeric tag → `malformed field '...'`; a repeated tag →
  `duplicate tag N`) are all reported and nothing else is checked.
- If MsgType is not `D`, report only `unsupported MsgType 'X' (expected D)`.
- Otherwise report **every** semantic error, in the order of the table, so the client can fix them all at once.

```java
ParseResult parse(String raw)   // sealed: Valid(NewOrderSingle) | Invalid(List<String> errors)
```

## Examples

| Message | Result |
|---|---|
| `8=FIX.4.4\|35=D\|11=ORD-1001\|55=AAPL\|54=1\|38=100\|40=2\|44=189.50` | VALID, BUY 100 AAPL LIMIT 189.50 |
| `8=FIX.4.4\|35=D\|11=ORD-1002\|55=MSFT\|54=2\|38=50\|40=1` | VALID, SELL 50 MSFT MARKET |
| `8=FIX.4.4\|35=D\|11=ORD-1003\|55=TSLA\|54=3\|38=-5\|40=2` | INVALID: side '3', qty not positive, 44 required for LIMIT |
| `8=FIX.4.4\|35=D\|11=ORD-1004\|11=ORD-1005\|55=VOD\|54=1\|38=10\|40=1\|garbage` | INVALID: duplicate tag 11, malformed field 'garbage' |
| `8=FIX.4.4\|35=F\|11=ORD-1006` | INVALID: unsupported MsgType 'F' |
| `8=FIX.4.4\|35=D\|11=ORD-1007\|54=2\|38=5\|40=1\|44=120.00` | INVALID: missing tag 55, 44 not allowed for MARKET |

## Constraints

- Messages up to 4 KB; you must never throw on bad input - always return `Invalid`.

## Hints

<details><summary>Hint 1</summary>
Two phases: split into a `Map<Integer, String>` (structure), then validate the map (semantics).
</details>

<details><summary>Hint 2</summary>
`String.split` takes a regex: `|` must be escaped as `"\\|"`. And `split` drops trailing empty strings unless you
pass a negative limit.
</details>

<details><summary>Hint 3</summary>
`putIfAbsent` returns the previous value: non-null means duplicate tag.
</details>

## Approach

Phase 1 splits on `\\|` with limit `-1`, finds the first `=`, parses the tag as a positive int, and uses
`putIfAbsent` to detect duplicates. Phase 2 reads each tag with a small `required(...)` helper and switch
expressions with `yield` for enumerated values. Numbers are parsed inside `try/catch NumberFormatException`.
The result is a sealed interface, and the caller renders it with a pattern-matching `switch`, which the
compiler checks is exhaustive.

Why collect all errors: one round trip per error is a bad client experience and creates retry storms.

## Complexity

- O(L) in the message length; O(number of fields) space.

## Edge cases to say out loud

- `"=value"` (empty tag), `"tag="` (empty value - treated as missing for required tags), trailing `|`.
- `38=1e3` or `38=+5`: `Long.parseLong("+5")` accepts the plus sign; decide if that is acceptable.
- Price precision: `new BigDecimal("189.5000")` is valid; tick-size validation is a separate rule.

## Follow-up questions

- **Checksum (tag 10) and BodyLength (tag 9)?** Real FIX: checksum = sum of all bytes up to tag 10, mod 256, three
  digits. Validate before parsing semantics; reject the message at session level if wrong.
- **Performance at 100k msgs/s?** Avoid regex `split` and substrings: scan bytes once, parse ints in place,
  reuse objects. Or use an existing FIX engine instead of hand-rolling (QuickFIX/J).
- **Unknown tags?** Ignore but log - forward compatibility.
- **Map it to the domain:** `NewOrderSingle` → `Order(orderId, accountId, instrumentId, side, type, quantity,
  limitPrice, NEW, createdAt)`, symbol resolved to ISIN via reference data, then published to `orders.v1`.
- **Idempotency:** ClOrdID is the client's idempotency key: a repeated ClOrdID within the session must be rejected
  as a duplicate (problem 02).

## Expected output of `main`

```text
Example 1: VALID clOrdId=ORD-1001 symbol=AAPL side=BUY qty=100 type=LIMIT limitPrice=189.50
Example 2: VALID clOrdId=ORD-1002 symbol=MSFT side=SELL qty=50 type=MARKET limitPrice=-
Example 3: INVALID [tag 54 invalid side '3', tag 38 must be a positive integer, tag 44 required for LIMIT]
Example 4: INVALID [duplicate tag 11, malformed field 'garbage']
Example 5: INVALID [unsupported MsgType 'F' (expected D)]
Example 6: INVALID [missing tag 55, tag 44 not allowed for MARKET]
```
