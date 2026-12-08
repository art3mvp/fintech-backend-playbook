# 12 · Price span (monotonic stack)

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Monotonic decreasing stack, online | 20 min |

## Problem

The instrument page shows a badge "highest close in N days". For each new daily close, return its **span**: the
number of consecutive days ending today (including today) whose close was less than or equal to today's
close. Closes arrive one per day; answer each one immediately.

```java
int next(long priceCents)   // in class PriceSpanner
```

## Examples

| Closes (cents) | Spans |
|---|---|
| `1520 1490 1470 1480 1470 1500 1530` | `1 1 1 2 1 5 7` |
| `1000 1000 1000` | `1 2 3` (equal counts) |
| `500 400 300` | `1 1 1` |

Day 5 (1500): previous closes 1470, 1480, 1470, 1490 are all `<= 1500`, 1520 is not → span 5.

## Constraints

- Up to 10^6 calls; each call must be amortised O(1).

## Hints

<details><summary>Hint 1</summary>
Brute force walks back from today: O(n) per day, O(n²) in total (a steadily rising market is the worst case).
</details>

<details><summary>Hint 2</summary>
Once a day is beaten by a later, higher-or-equal close, it can never be the "blocking" day for any future close.
</details>

<details><summary>Hint 3</summary>
Keep a stack of (price, span) with strictly decreasing prices. When popping, add the popped span to yours.
</details>

## Approach

Stack of `(price, span)`. For a new price, start with span 1, pop every entry with price `<=` the new one and
add its span, then push `(price, span)`. The stack stays strictly decreasing from bottom to top.

Use `ArrayDeque` (`push`/`pop`/`peek`) - never `java.util.Stack`, which is synchronized and extends `Vector`.

## Complexity

- Each day is pushed once and popped at most once: amortised O(1) per call, O(n) total; O(n) space worst case
  (a falling market keeps everything on the stack).

## Edge cases to say out loud

- Equal prices: `<=` (spans include equal days). If the rule were "strictly lower", use `<`.
- First day: span 1.

## Follow-up questions

- **Next greater element / "days until a higher close"?** The same stack, processed left-to-right, answering for
  the popped elements.
- **Largest rectangle in a histogram / max volume window?** Same monotonic-stack idea.
- **Span for many instruments?** One spanner per instrument in a `Map<String, PriceSpanner>`; partition the
  `prices.v1` stream by instrument so a single thread owns each spanner.
- **Survive a restart?** The stack is small and derived: rebuild from the last N closes, or snapshot it.

## Expected output of `main`

```text
Example 1: [1, 1, 1, 2, 1, 5, 7] bruteForceAgrees=true
Example 2: [1, 2, 3] bruteForceAgrees=true
Example 3: [1, 1, 1] bruteForceAgrees=true
```
