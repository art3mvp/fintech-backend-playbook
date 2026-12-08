# 04 · Best profit with unlimited round trips

| Difficulty | Pattern | Target time |
|---|---|---|
| Easy | Greedy (sum of positive moves) / valley-peak | 10-15 min |

## Problem

Same daily prices as problem 03, but now the client may do any number of round trips. At most one unit is
held at a time (you must sell before buying again); a sell and a new buy may happen on the same day.
Return the maximum total profit and the list of round trips that achieves it (buy at each local valley,
sell at the next local peak).

```java
long maxProfitCents(long[] prices)
List<RoundTrip> roundTrips(long[] prices)   // record RoundTrip(int buyDay, int sellDay)
```

## Examples

| Prices (cents) | Profit | Trips |
|---|---|---|
| `710 150 530 340 640 410` | 6.80 | `1->2, 3->4` (3.80 + 3.00) |
| `100 200 300 400` | 3.00 | `0->3` |
| `500 400 300` | 0.00 | none |

## Constraints

- 0 ≤ n ≤ 10^6, prices in cents fit in `long`.

## Hints

<details><summary>Hint 1</summary>
A long rise from 100 to 400 gives the same profit as buying and selling every day of the rise: 100 + 100 + 100.
</details>

<details><summary>Hint 2</summary>
So the answer is the sum of every positive day-to-day difference.
</details>

## Approach

**Greedy argument (say this out loud):** any round trip from day i to day j earns `p[j] - p[i]`, which equals the
sum of the daily differences in between. Including a negative difference can only lower the total, and
nothing stops us from taking every positive one, so summing positive differences is optimal.

`IntStream.range(1, n).mapToLong(i -> Math.max(0, p[i] - p[i-1])).sum()` is a readable one-liner.

To report trades, walk down to a valley, then up to a peak, record `(valley, peak)` and repeat. The
`while` loops are clearer than a stream here because the index jumps.

## Complexity

- Time O(n), space O(1) for the profit (O(number of trips) for the list).

## Edge cases to say out loud

- Flat sequences: no trade (the valley loop uses `<=`, so equal prices do not create zero-profit trips).
- Overflow: up to 10^6 differences of up to 10^9 → 10^15, fits in `long`, not in `int`.

## Follow-up questions

- **Transaction fee f per round trip?** Greedy breaks (many tiny trades lose to fees). Use the two-state DP:
  `cash = max(cash, hold + p - f)`, `hold = max(hold, cash - p)`.
- **Cooldown of one day after selling?** Three states (hold, just-sold, rest); still O(n).
- **At most k trades?** Problem 23.
- **Is it realistic?** No: it assumes perfect hindsight. In a broker it is useful as an upper bound in back-tests.

## Expected output of `main`

```text
Example 1: profit=6.80 trips=[1->2, 3->4]
Example 2: profit=3.00 trips=[0->3]
Example 3: profit=0.00 trips=[]
```
