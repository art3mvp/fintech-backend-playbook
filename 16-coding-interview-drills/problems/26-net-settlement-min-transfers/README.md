# 26 · Net settlement with the fewest transfers

| Difficulty | Pattern | Target time |
|---|---|---|
| Hard | Hash map netting + backtracking (exact) vs greedy heaps | 35-40 min |

## Problem

During the day Acme's internal entities and clearing accounts accumulate obligations `(debtor, creditor, amount)`.
At the end of the day only **net** positions need to move. Compute each party's net balance (positive = is owed
money), then settle with **as few transfers as possible**. Return the greedy plan and the optimal plan, and
show that both settle every balance. (Amounts in whole units for readability; cents in production.)

```java
SortedMap<String, Long> netBalances(List<Debt> debts)
List<Transfer> greedy(SortedMap<String, Long> net)
List<Transfer> optimal(SortedMap<String, Long> net)
```

## Examples

Example 1 - debts: `X→A 2, X→B 3, X→C 1, Y→A 2, Y→C 2` (5 transfers if paid one by one).
Net: `A +4, B +3, C +3, X −6, Y −4`.

- Greedy (largest debtor pays largest creditor): `X pays A 4, Y pays B 3, X pays C 2, Y pays C 1` - **4** transfers.
- Optimal: `Y pays A 4, X pays B 3, X pays C 3` - **3** transfers, because `{A, Y}` and `{B, C, X}` each sum to zero.

Example 2 - debts `A→B 30, B→C 20, C→A 10`. Net `A −20, B +10, C +10`. Both plans need 2 transfers
(greedy: `A pays B 10, A pays C 10`; the backtracking finds `A pays B 20, B pays C 10`, also valid).

## Constraints

- Up to 10^5 debts, but at most ~15 parties with a non-zero net balance (the exact search is exponential).

## Hints

<details><summary>Hint 1</summary>
Only net balances matter; who owed whom originally is irrelevant once netted.
</details>

<details><summary>Hint 2</summary>
n non-zero parties can always be settled in at most n − 1 transfers. Each group of parties whose balances sum to
zero saves one transfer, so the minimum is n − (maximum number of zero-sum groups).
</details>

<details><summary>Hint 3</summary>
Backtracking: take the first non-zero balance i and try settling it fully against every j with the opposite sign;
recurse; undo. Prune branches that cannot beat the best found.
</details>

## Approach

- **Netting:** `TreeMap.merge` +amount for the creditor, −amount for the debtor; drop zeros.
- **Greedy:** two max-heaps (creditors, debtors by absolute value); repeatedly settle `min(c, d)` between the tops
  and re-insert the leftover. At most n − 1 transfers, O(n log n). Not always minimal (example 1).
- **Optimal:** DFS over the balance array: skip zeros; for each opposite-sign j, record the transfer, add `bal[i]`
  into `bal[j]`, recurse on i + 1, undo. Prune when `path + 1 >= best`.
- `settlesAll` re-applies the plan to the balances and checks all are zero - write such a checker in an
  interview when the output is hard to verify by eye.

## Complexity

- Netting O(m log n). Greedy O(n log n).
- Backtracking O((n − 1)!) in the worst case; pruning helps a lot in practice. Bitmask DP alternative:
  `dp[mask] = max zero-sum groups`, O(2^n · n), deterministic and fine for n ≤ 20.

## Edge cases to say out loud

- All balances already zero → no transfers.
- Balances must sum to zero; if not, the input is corrupt: fail loudly.
- The optimal plan may route money through a party (example 2: B receives 20 and forwards 10). Fewest
  transfers is not the same as least money moved - clarify the objective.

## Follow-up questions

- **Is minimum transfers what the business wants?** Often not: payment fees, cut-off times, currencies and
  counterparty limits matter more. Greedy (n − 1 at most) is usually good enough, predictable and fast.
- **Multi-currency?** Net per currency independently; never net EUR against USD without an FX trade.
- **Idempotent execution?** Generate the plan with a deterministic settlement id per (date, currency, from, to)
  so re-running the job does not pay twice; the bank/payment API receives that id as idempotency key.
- **Exactly zero after rounding?** Work in minor units (`long` cents) - no rounding at all.

## Expected output of `main`

```text
Example 1: net={A=4, B=3, C=3, X=-6, Y=-4}
  greedy (4): [X pays A 4, Y pays B 3, X pays C 2, Y pays C 1]
  optimal (3): [Y pays A 4, X pays B 3, X pays C 3]
  both settle all balances: true
Example 2: net={A=-20, B=10, C=10}
  greedy (2): [A pays B 10, A pays C 10]
  optimal (2): [A pays B 20, B pays C 10]
  both settle all balances: true
```
