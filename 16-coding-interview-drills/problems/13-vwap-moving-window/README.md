# 13 · Rolling VWAP and simple moving average

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Sliding window with running sums | 20-25 min |

## Problem

`pricing-service` publishes two indicators for each instrument on every trade:

1. **VWAP over the last W seconds** - volume-weighted average price of trades with timestamp in
   `(now - W, now]`: `sum(price * qty) / sum(qty)`, rounded to 4 decimals, `HALF_EVEN`.
2. **SMA(N)** - plain average of the last N trade prices (fewer at the start), 4 decimals.

Trades arrive with non-decreasing timestamps. Prices are `BigDecimal`, quantities are positive `long`.

```java
BigDecimal onTrade(Trade t)          // WindowVwap
BigDecimal next(BigDecimal price)    // SimpleMovingAverage
```

## Examples

W = 60 s, N = 3

| ts | price | qty | VWAP(60s) | SMA(3) |
|---|---|---|---|---|
| 0 | 10.00 | 100 | 10.0000 | 10.0000 |
| 10 | 10.50 | 300 | 4150 / 400 = 10.3750 | 10.2500 |
| 30 | 10.20 | 100 | 5170 / 500 = 10.3400 | 10.2333 |
| 65 | 10.40 | 200 | ts 0 expires: 6250 / 600 = 10.4167 | 10.3667 |
| 100 | 10.00 | 400 | ts 10, 30 expire: 6080 / 600 = 10.1333 | 10.2000 |

## Constraints

- Up to 10^6 trades; each update must be amortised O(1).

## Hints

<details><summary>Hint 1</summary>
Recomputing the sums over the whole window each time is O(window). What changes between two calls?
</details>

<details><summary>Hint 2</summary>
Keep the trades of the window in a queue plus two running sums; add on enter, subtract on exit.
</details>

## Approach

`ArrayDeque<Trade>` holds the window. On each trade: append it, add `price * qty` and `qty` to the running
sums, then evict from the head while `head.ts <= now - W`, subtracting the evicted values. The new trade is
never evicted (W > 0), so the volume is never zero and the division is safe.

SMA is the count-based version of the same window: evict when `size > N`.

Why `BigDecimal` and not `double`: running sums with doubles accumulate error, and subtracting from a
running sum is exactly where floating-point error shows up. Always pass scale and `RoundingMode` to `divide` -
without them a non-terminating result (10/3) throws `ArithmeticException`.

## Complexity

- Amortised O(1) per trade (each trade is added and removed once); space O(trades in the window).

## Edge cases to say out loud

- Window boundary: `(now - W, now]` - a trade exactly W seconds old is out. State it.
- Several trades with the same timestamp.
- Late (out-of-order) trades break the queue assumption - see follow-ups.

## Follow-up questions

- **Out-of-order trades?** Accept a bounded lateness (watermark): buffer for X ms and sort, or use time buckets
  (one bucket per second with sums) so a late trade just updates its bucket.
- **Memory for a 1-day window on a liquid instrument?** Use per-second buckets: at most 86 400 buckets with two
  sums each, independent of trade count.
- **Thousands of instruments?** One window per instrument, partitioned by instrument id (Kafka key), single
  writer per instrument - no locks needed.
- **EMA instead of SMA?** `ema = alpha * price + (1 - alpha) * ema`: O(1) memory, no window at all.
- **Exact VWAP for the trading day** (benchmark for execution quality)? It is the same formula with no eviction.

## Expected output of `main`

```text
VWAP(60s): [10.0000, 10.3750, 10.3400, 10.4167, 10.1333]
SMA(3):    [10.0000, 10.2500, 10.2333, 10.3667, 10.2000]
```
