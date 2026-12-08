# 03 · Best single round trip

| Difficulty | Pattern | Target time |
|---|---|---|
| Easy | One pass with running minimum | 10-15 min |

## Problem

A back-testing tool receives the daily closing prices of one instrument (in cents). A client may buy once
and sell once on a later day. Return the most profitable round trip: the buy day, the sell day and the
profit. If no round trip makes money, return buy/sell day `-1` and profit `0`. If several round trips tie,
return the one found first when scanning days left to right (earliest sell day, then earliest buy day).

```java
RoundTrip bestSingleRoundTrip(long[] pricesCents)   // record RoundTrip(int buyDay, int sellDay, long profitCents)
```

## Examples

| Prices (cents) | Result |
|---|---|
| `710 150 530 340 640 410` | buy day 1 (1.50), sell day 4 (6.40), profit 4.90 |
| `700 600 500` | no trade, profit 0.00 |
| `500` | no trade, profit 0.00 |
| `300 300 310 290 310` | buy day 3, sell day 4, profit 0.20 |

## Constraints

- 0 ≤ n ≤ 10^6, prices 1 ≤ p ≤ 10^9 cents. Selling on the buy day is not allowed (profit would be 0 anyway).

## Hints

<details><summary>Hint 1</summary>
The brute force checks all pairs (i &lt; j): O(n²). Say it, then improve.
</details>

<details><summary>Hint 2</summary>
If you decide to sell on day j, the best buy day is simply the cheapest day before j.
</details>

## Approach

Scan once. Keep `minDay`, the cheapest day seen so far. For each day compute `price[day] - price[minDay]`
and keep the best. Update `minDay` **after** computing the profit so a day is never both buy and sell.

Why `long` cents and not `double`: prices are money; doubles cannot represent 0.10 exactly and sums drift.
In HackerRank problems prices often come as `int`; widen to `long` before subtracting or multiplying.

## Complexity

- Time O(n), space O(1).

## Edge cases to say out loud

- Empty or single-element input: no trade.
- Strictly decreasing prices: no trade (not a negative profit - the client can just not trade).
- Ties: strict `>` keeps the first best; `>=` would keep the last. Say which one you chose.

## Follow-up questions

- **Unlimited trades?** Problem 04. **At most k trades?** Problem 23 (DP).
- **Prices arrive as a live stream?** The same two variables work online: O(1) per tick.
- **Transaction fee per round trip?** Subtract it from each candidate profit; the scan stays the same for one trade.
- **Why is this a "sliding window"?** The window is [minDay, day]; the left edge jumps whenever a new minimum appears.

## Expected output of `main`

```text
Example 1: buyDay=1 sellDay=4 profit=4.90
Example 2: buyDay=-1 sellDay=-1 profit=0.00
Example 3: buyDay=-1 sellDay=-1 profit=0.00
Example 4: buyDay=3 sellDay=4 profit=0.20
```
