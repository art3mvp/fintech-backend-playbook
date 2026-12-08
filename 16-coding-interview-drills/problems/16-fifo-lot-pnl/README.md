# 16 · FIFO lot matching and realised P&L

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Queue simulation with partial consumption | 20-25 min |

## Problem

For tax reporting, some jurisdictions require **FIFO**: each sell consumes the oldest open buy lots first.
Given the chronological trades of one account in one instrument, print the realised P&L of every sell, the
total realised P&L and the open lots that remain. A sell larger than the held quantity is rejected.

```java
BigDecimal sell(long qty, BigDecimal price)   // in class FifoBook; buy(qty, price) opens a lot
```

## Examples

```
BUY  100 @ 10.00         lots: [100@10.00]
BUY   50 @ 12.00         lots: [100@10.00, 50@12.00]
SELL 120 @ 15.00         100*(15-10) + 20*(15-12) = 500 + 60 = 560.00     lots: [30@12.00]
BUY   30 @ 11.00         lots: [30@12.00, 30@11.00]
SELL  40 @  9.00         30*(9-12) + 10*(9-11) = -90 - 20 = -110.00      lots: [20@11.00]
total realised = 450.00, open lots = [20@11.00]
```

Second example: `SELL 10 @ 5.00` with nothing held → rejected.

## Constraints

- Up to 10^6 trades; positive quantities; prices with 2 decimals.

## Hints

<details><summary>Hint 1</summary>
"Oldest first" means a queue.
</details>

<details><summary>Hint 2</summary>
A sell may consume several whole lots and part of one more. The partial remainder goes back to the *front*.
</details>

## Approach

`ArrayDeque<Lot>`; `Lot` is an immutable record, so a partial consumption is `pollFirst()` +
`addFirst(new Lot(rest, price))`. Keep a running `held` counter so the "enough quantity?" check is O(1) and is
done **before** mutating the queue (no half-applied sells).

## Complexity

- Each lot is fully consumed at most once; a sell creates at most one partial lot. Total O(n) amortised.
- Space O(open lots).

## Edge cases to say out loud

- Sell exactly equal to the head lot: no remainder pushed back.
- Sell of everything: the queue becomes empty.
- Losses are negative P&L; `BigDecimal.subtract` handles the sign.

## Follow-up questions

- **LIFO?** Use the deque from the other end (`pollLast`). **Specific lot identification?** Map lot id → lot.
- **Short selling allowed?** Keep a second queue of short lots; a buy first covers shorts FIFO.
- **Corporate actions (split 2:1)?** Adjust every open lot: quantity × 2, price ÷ 2, total cost unchanged.
- **Fees?** Add buy fees to the lot's cost basis; subtract sell fees from proceeds.
- **Where is this stored?** One row per open lot (`accountId, instrumentId, lotId, qty, price, openedAt`); a sell
  updates rows in one transaction, ordered by `openedAt`.

## Expected output of `main`

```text
Example 1:
  SELL 120 @ 15.00 realised=560.00
  SELL 40 @ 9.00 realised=-110.00
  total realised=450.00 open lots=[20@11.00]
Example 2:
  SELL 10 @ 5.00 REJECTED: insufficient quantity (held 0)
  total realised=0 open lots=[]
```
