# 23 · Maximum profit with at most k round trips (DP)

| Difficulty | Pattern | Target time |
|---|---|---|
| Hard | Dynamic programming (state machine DP) | 30-35 min |

## Problem

The back-tester of problems 03/04 now limits the strategy to **at most k round trips** (buy then sell, one unit
held at a time, sells before the next buy). Return the maximum total profit in cents.

```java
long maxProfit(long[] pricesCents, int k)
```

## Examples

| Prices | k=0 | k=1 | k=2 | k=3 |
|---|---|---|---|---|
| `710 150 530 340 640 410` | 0.00 | 4.90 | 6.80 | 6.80 |
| `300 280 350 320 400 100 180` | 0.00 | 1.20 | 2.00 | 2.30 |

Second row: k=1 → 2.80→4.00; k=2 → 2.80→4.00 + 1.00→1.80; k=3 → 2.80→3.50 + 3.20→4.00 + 1.00→1.80.

## Constraints

- n ≤ 10^4, k ≤ 100 (so O(n·k) = 10^6 is fine).

## Hints

<details><summary>Hint 1</summary>
Describe the state on a given day: how many round trips are still allowed, and do I hold the stock or not?
</details>

<details><summary>Hint 2</summary>
Write the recursion with memoisation first (top-down). Every day you either do nothing, or buy (if flat), or sell
(if holding).
</details>

<details><summary>Hint 3</summary>
Bottom-up: `buy[j]` = best cash while holding in trade j, `sell[j]` = best cash after closing trade j.
</details>

## Approach

**Top-down (say this first):** `best(day, tradesLeft, holding)`:
- skip: `best(day+1, tradesLeft, holding)`
- if flat: `-p[day] + best(day+1, tradesLeft, 1)`
- if holding: `p[day] + best(day+1, tradesLeft-1, 0)`
Memoise on `(day, tradesLeft, holding)`: O(n·k) states, O(1) each.

**Bottom-up:** for each price, for j = 1..k:
`buy[j] = max(buy[j], sell[j-1] - price)` and `sell[j] = max(sell[j], buy[j] + price)`.
Initialise `buy` with a very negative value (`Long.MIN_VALUE / 2`, so adding a price cannot overflow).

**Shortcut:** if `k >= n/2`, the limit can never bind (a round trip needs 2 days), so use the greedy of problem 04.

## Complexity

- Time O(n·k), space O(k) bottom-up (O(n·k) for the memo table).

## Edge cases to say out loud

- k = 0, n < 2: profit 0.
- Huge k: the shortcut avoids allocating useless arrays.
- Same-day sell and buy is harmless (zero profit).

## Follow-up questions

- **Fee per round trip?** Subtract it when selling: `sell[j] = max(sell[j], buy[j] + price - fee)`.
- **Cooldown day after a sell?** Use yesterday's `sell[j-1]` when buying (keep a copy of the previous day).
- **Return the actual trades?** Keep parent pointers in the memo version, or store the decision per state.
- **Why DP and not greedy?** With a limit on trades, taking every positive move is no longer allowed; you must
  decide which moves to merge or drop - overlapping subproblems with optimal substructure.
- **Reality check:** this optimises over the past (look-ahead bias); in back-testing it is an upper bound, not a
  strategy.

## Expected output of `main`

```text
Example 1: k=0->0.00 k=1->4.90 k=2->6.80 k=3->6.80 memoAgrees=true
Example 2: k=0->0.00 k=1->1.20 k=2->2.00 k=3->2.30 memoAgrees=true
```
