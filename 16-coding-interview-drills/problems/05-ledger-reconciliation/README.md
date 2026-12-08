# 05 · Reconcile the ledger against the bank statement

| Difficulty | Pattern | Target time |
|---|---|---|
| Easy | Hash map indexing + set differences | 15-20 min |

## Problem

Every night `portfolio-service` compares the cash movements in Acme's internal ledger with the custodian bank's
statement. Each entry is `(txId, amount)`. Produce a report with:

1. `onlyInLedger` - ids booked internally but missing at the bank (sorted),
2. `onlyInBank` - ids the bank has but we do not (sorted),
3. `mismatches` - ids present in both with different amounts (sorted by id).

Amounts are decimals and may be written with different scales (`10.0` vs `10.00`): those are equal.

```java
Report reconcile(List<Entry> ledger, List<Entry> bank)   // record Entry(String txId, BigDecimal amount)
```

## Examples

Ledger: `TX1 100.00, TX2 250.50, TX3 75.00, TX5 10.0`
Bank: `TX1 100.00, TX2 250.05, TX4 30.00, TX5 10.00`

Result: `onlyInLedger=[TX3]`, `onlyInBank=[TX4]`, `mismatches=[TX2 ledger=250.50 bank=250.05]`.
`TX5` matches because 10.0 and 10.00 are the same amount.

Ledger `A 1.50, B 2` vs bank `B 2.00, A 1.5` → everything empty.

## Constraints

- Up to 10^6 entries per side. Ids are unique within one side (a duplicate is an error).

## Hints

<details><summary>Hint 1</summary>
Nested loops are O(n·m). Index one side by id first.
</details>

<details><summary>Hint 2</summary>
`new BigDecimal("10.0").equals(new BigDecimal("10.00"))` is false. Which method compares the value only?
</details>

## Approach

Index both lists into `Map<String, BigDecimal>` with `Collectors.toMap` (it throws on duplicate keys, which
is the behaviour we want). Then three streams over key sets: missing on each side, and present-in-both with
`compareTo != 0`. Sorting keeps the output deterministic.

## Complexity

- Time O((n + m) log(n + m)) because of the sorting; O(n + m) without it.
- Space O(n + m).

## Edge cases to say out loud

- `BigDecimal.equals` compares scale too; `compareTo` compares value. This is a classic money bug.
- Duplicate ids on one side: fail loudly (or switch to a multiset - see follow-ups).
- Negative amounts (refunds) are fine; the comparison does not care about sign.

## Follow-up questions

- **Files too big for memory (100 M rows)?** Sort both files by id (external sort) and do a merge-join with two
  pointers: O(1) memory, one pass. Or load into a database and use a `FULL OUTER JOIN`.
- **Ids do not match, only (date, amount, reference)?** Match on a composite key, then fuzzy-match leftovers with
  a tolerance window on date; report confidence.
- **Duplicates allowed?** Use `Map<String, List<BigDecimal>>` or count occurrences per (id, amount).
- **Timing differences?** An entry may arrive at the bank one day later. Keep unmatched items open for N days
  before raising a break.
- **How do you make the nightly job safe to re-run?** Write the report keyed by (date, run) and upsert breaks
  idempotently.

## Expected output of `main`

```text
Example 1: onlyInLedger=[TX3] onlyInBank=[TX4] mismatches=[TX2 ledger=250.50 bank=250.05]
Example 2: onlyInLedger=[] onlyInBank=[] mismatches=[]
```
