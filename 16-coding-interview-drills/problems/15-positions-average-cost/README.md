# 15 · Aggregate fills into positions (average cost)

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Map keyed by composite record + immutable value objects | 25 min |

## Problem

`portfolio-service` consumes fills from `executions.v1` and maintains one position per
`(accountId, instrumentId)` using the **average-cost** method:

- BUY q @ p: `avg = (qty * avg + q * p) / (qty + q)` (4 decimals, `HALF_EVEN`), `qty += q`.
- SELL q @ p: realised P&L += `(p - avg) * q` (2 decimals); `qty -= q`; `avg` unchanged; a position that goes
  to zero resets `avg` to 0.
- No short selling: a SELL larger than the position is rejected and does not change anything.

Process fills in order; print the rejected fills, then every position sorted by account and instrument.

```java
Result process(List<Fill> fills)
// record Fill(String accountId, String instrumentId, Side side, long qty, BigDecimal price)
```

## Examples

```
A1 AAPL BUY  10 @ 150.00   -> qty 10, avg 150.0000
A1 AAPL BUY  30 @ 160.00   -> qty 40, avg (1500 + 4800) / 40 = 157.5000
A1 MSFT BUY   5 @ 400.00
A1 AAPL SELL 15 @ 170.00   -> realised (170 - 157.5) * 15 = 187.50, qty 25
A2 AAPL BUY 100 @ 155.00
A1 MSFT SELL  5 @ 390.00   -> realised -50.00, position flat
A2 AAPL SELL 120 @ 156.00  -> REJECTED (held 100)
```

Result:

```
REJECTED A2 AAPL SELL 120 (held 100)
A1 AAPL qty=25  avg=157.5000 realised=187.50
A1 MSFT qty=0   avg=0.0000   realised=-50.00
A2 AAPL qty=100 avg=155.0000 realised=0.00
```

## Constraints

- Up to 10^6 fills, 10^5 accounts. Quantities positive `long`; prices positive `BigDecimal` with 2 decimals.

## Hints

<details><summary>Hint 1</summary>
The map key is two fields: use a `record PositionKey(accountId, instrumentId)` - records give you correct
`equals`/`hashCode` for free. String concatenation keys (`acc + ":" + ins`) work but are fragile.
</details>

<details><summary>Hint 2</summary>
Make `Position` immutable with `buy(...)`/`sell(...)` returning a new `Position`. It is easier to test and to
reason about, and the map update is a single `put`.
</details>

## Approach

`TreeMap<PositionKey, Position>` with a comparator on (account, instrument) for sorted output (a `HashMap`
plus a final sort is equally fine). A loop over fills, a `switch` on side. The rejection check happens before
any state change.

## Complexity

- O(n log p) with the TreeMap (p positions), O(n) with a HashMap; O(p) space.

## Edge cases to say out loud

- Selling the whole position: average cost resets.
- Rounding: avg is rounded on every buy. Over many buys this drifts slightly - see follow-ups.
- A fill for an unknown position starts from `Position.FLAT`.

## Follow-up questions

- **Rounding drift?** Store `totalCost` (exact `BigDecimal`) and `qty`; derive avg only for display. On a sell,
  remove `totalCost * q / qty` and decide where the rounding remainder goes (a full close removes all of it).
- **FIFO instead of average cost?** Problem 16. Tax rules differ per country: Acme operates in several, so the
  cost-basis method is a per-jurisdiction strategy (an interface with two implementations).
- **Same fill delivered twice by Kafka?** Deduplicate by `executionId` (store processed ids with the position in one
  transaction) - otherwise the position is double counted.
- **Ordering?** Partition `executions.v1` by `accountId` so all fills of an account are processed in order by one
  consumer.
- **Multi-currency?** Positions are per instrument in the instrument's currency; convert to the account's base
  currency only for valuation, with the FX rate stored alongside.

## Expected output of `main`

```text
Example 1:
  REJECTED A2 AAPL SELL 120 (held 100)
  A1 AAPL qty=25 avg=157.5000 realised=187.50
  A1 MSFT qty=0 avg=0.0000 realised=-50.00
  A2 AAPL qty=100 avg=155.0000 realised=0.00
```
