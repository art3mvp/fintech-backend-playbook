# 21 · Invest new cash towards target weights (greedy rebalancing)

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Sorting/heap + greedy | 25 min |

## Problem

A managed portfolio has target weights per fund. The client deposits new cash. To avoid realising gains, Acme
never sells: it only **buys with the new cash**, in fixed lots (e.g. 100.00 EUR). Allocate the cash greedily:
repeatedly buy one lot of the fund whose **gap to target** is largest, where

```
finalTotal = sum(current values) + cash
gap(fund)  = finalTotal * targetWeight - currentValue(fund)     (updated after every lot)
```

Stop when the remaining cash is smaller than one lot or no fund has a positive gap. Ties: alphabetical fund id.
Report the buys, the weights after the buys (2 decimals) and the cash left.

```java
Allocation allocate(List<Holding> holdings, long cashCents, long lotCents)
// record Holding(String id, long valueCents, int targetBp)  - weights in basis points, sum 10 000
```

## Examples

Holdings: `EQ_WORLD 6000.00 (50%)`, `BONDS 2500.00 (30%)`, `EM 1000.00 (20%)`; cash 1000.00; lot 100.00.

`finalTotal = 10500.00`, targets `5250 / 3150 / 2100`, initial gaps `EQ -750`, `BONDS +650`, `EM +1100`.
EM receives lots until its gap (700 → 600) drops below BONDS' 650, then the two alternate:

```
BUY BONDS 300.00, BUY EM 700.00
weights after: BONDS 26.67%  EM 16.19%  EQ_WORLD 57.14%   cash left 0.00
```

Cash 50.00 with lot 100.00 → no trades, cash left 50.00.

## Constraints

- Up to 1000 funds; cash / lot up to 10^5 lots.

## Hints

<details><summary>Hint 1</summary>
At every step you need "the fund with the largest gap" and then that gap changes: a max-heap with re-insert.
</details>

<details><summary>Hint 2</summary>
Records are immutable and heap keys must not be mutated in place: poll, create a new record, offer it back.
</details>

## Approach

Validate that weights sum to 10 000 bp. Compute gaps in cents using `long` arithmetic. Max-heap ordered by gap
descending, then id. Loop while cash ≥ lot: poll the top; if its gap ≤ 0 stop; else record a buy, reduce cash,
re-insert with `gap - lot`.

**Why greedy is reasonable here:** each lot goes where it reduces the largest deviation, which minimises the
maximum underweight at every step for equal-sized lots. It is not a proof of optimality for every objective
(for example, minimising the sum of squared deviations with lots that do not divide gaps evenly) - say that.

## Complexity

- O((cash / lot) · log f + f log f) time for f funds; O(f) space.

## Edge cases to say out loud

- Weights not summing to 100%: reject.
- Rounding of `finalTotal * bp / 10000` (integer division truncates): the sum of targets can be a few cents below
  the total; harmless here, but say where the remainder goes.
- Everyone overweight: impossible with positive cash in this model (gaps sum to the cash), but the guard stays.

## Follow-up questions

- **Faster than one lot at a time?** "Water-filling": sort gaps descending, find the level L such that
  `sum(max(0, gap_i - L)) = cash`, then round to lots - O(f log f) independent of the cash amount.
- **Selling allowed?** Then every fund moves exactly to target: the trades are just the gaps (positive = buy,
  negative = sell); the interesting part becomes minimising taxes and transaction costs.
- **Fractional shares vs whole shares?** Lots become `price * n` per instrument and differ per fund: the greedy
  then compares gap reduction per lot, and it becomes a knapsack-like problem.
- **Production concerns:** prices move between computing and executing - use limit orders or re-check drift,
  and generate the orders idempotently (one rebalance id per client per day).

## Expected output of `main`

```text
Example 1: BUY BONDS 300.00, BUY EM 700.00 | weights after: BONDS=26.67% EM=16.19% EQ_WORLD=57.14% | cash left 0.00
Example 2: no trades | weights after: BONDS=26.18% EM=10.47% EQ_WORLD=62.83% | cash left 50.00
```
