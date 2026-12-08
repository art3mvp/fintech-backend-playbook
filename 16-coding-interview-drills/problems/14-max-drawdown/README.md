# 14 · Maximum drawdown

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | One pass with running maximum | 15-20 min |

## Problem

The portfolio analytics screen shows the **maximum drawdown** of a client's account: the largest fall from a
previous peak to a later trough, *relative to that peak*. Given daily account values in cents (all positive),
return the peak index, the trough index and the drawdown as a percentage with 2 decimals. If the value never
falls, report no drawdown.

```java
Drawdown maxDrawdown(long[] equityCents)   // record Drawdown(int peakIdx, int troughIdx, BigDecimal percent)
```

## Examples

| Equity | Result |
|---|---|
| `10000 11000 10500 12000 9000 9500 13000 11700` | peak 3 (12000) → trough 4 (9000): 25.00% |
| `100 200 300` | no drawdown |
| `5000 4000 4500 3000 6000 4200` | peak 0 → trough 3: 40.00% (the later 30% fall is smaller) |
| `1000 500 10000 8000` | peak 0 → trough 1: 50.00% (2000 absolute later, but only 20%) |

## Constraints

- Up to 10^6 values, each up to 10^12 cents.

## Hints

<details><summary>Hint 1</summary>
This is problem 03 turned upside down: for each day, the best "peak" is the highest value before it.
</details>

<details><summary>Hint 2</summary>
Compare relative falls without dividing: a/b > c/d  ⇔  a·d > c·b when b, d > 0.
</details>

## Approach

Scan once keeping the index of the running peak. For each non-peak day compute `fall = peakValue - value`
and keep the largest `fall / peakValue`. Example 4 is why you cannot compare absolute falls.

Comparing ratios by cross-multiplication keeps everything in exact integer arithmetic; `Math.multiplyExact`
throws instead of silently overflowing if the inputs are bigger than promised. The percentage is computed
once at the end with `BigDecimal` and `HALF_EVEN`.

## Complexity

- O(n) time, O(1) space.

## Edge cases to say out loud

- Monotonic increase: no drawdown.
- Equal to the peak again (`value == peak`): fall 0, not a new peak, harmless.
- Several equal drawdowns: strict `>` keeps the first.

## Follow-up questions

- **Account values are affected by deposits/withdrawals.** A withdrawal is not a loss. Compute drawdown on a
  time-weighted return index (chain daily returns excluding cash flows), not on raw balances.
- **Drawdown duration / recovery date?** Track when the value first gets back above the peak.
- **Rolling 1-year max drawdown?** Needs the running max over a sliding window: monotonic deque (sliding window
  maximum), O(n).
- **Double vs BigDecimal here?** The ratio is not money; a `double` result for display is defensible, but the inputs
  stay exact and the comparison stays exact.

## Expected output of `main`

```text
Example 1: peak=3 trough=4 maxDrawdown=25.00%
Example 2: no drawdown (0.00%)
Example 3: peak=0 trough=3 maxDrawdown=40.00%
Example 4: peak=0 trough=1 maxDrawdown=50.00%
```
