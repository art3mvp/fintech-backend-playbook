# 25 · FX conversion: reachability, best rate, arbitrage

| Difficulty | Pattern | Target time |
|---|---|---|
| Hard | Graph: BFS + Bellman-Ford on products | 35-40 min |

## Problem

`pricing-service` holds directed FX quotes from several liquidity providers: `(from, to, rate)` means 1 unit of
`from` buys `rate` units of `to`. The reverse direction is a separate quote (because of the bid/ask spread).
A client in a multi-currency account wants to convert `src` into `dst`, possibly through intermediate currencies.

1. Is `dst` reachable from `src` at all?
2. What is the **best achievable rate** (maximum product of rates along a path) and which path gives it?
3. Is there an **arbitrage** in the quote set (a cycle whose product is greater than 1)? If so, "best rate" is
   undefined and the quotes must be flagged.

Use `BigDecimal` with a fixed `MathContext`; print rates with 4 decimals.

## Examples

Quotes: `EUR→USD 1.0800, USD→JPY 150.00, EUR→JPY 161.00, USD→EUR 0.9200, GBP→EUR 1.1600, JPY→USD 0.00665`

```mermaid
graph LR
    GBP -- 1.16 --> EUR
    EUR -- 1.08 --> USD
    USD -- 0.92 --> EUR
    USD -- 150.00 --> JPY
    EUR -- 161.00 --> JPY
    JPY -- 0.00665 --> USD
```

| Query | Answer |
|---|---|
| EUR → JPY | 162.0000 via EUR > USD > JPY (beats the direct 161.00) |
| GBP → JPY | 187.9200 via GBP > EUR > USD > JPY (1.16 × 1.08 × 150) |
| JPY → GBP | unreachable (no quote into GBP) |
| arbitrage? | false (EUR→USD→EUR = 0.9936, USD→JPY→USD = 0.9975, ...) |

Changing `USD→EUR` to 0.9300 makes `EUR→USD→EUR = 1.0044 > 1` → arbitrage = true.

## Constraints

- Up to 200 currencies and 5000 quotes.

## Hints

<details><summary>Hint 1</summary>
Reachability is plain BFS on the directed graph.
</details>

<details><summary>Hint 2</summary>
"Maximum product" becomes "shortest path" with weights `-log(rate)`. Rates above 1 give negative weights, so
Dijkstra is not safe. Which algorithm handles negative weights and detects negative cycles?
</details>

<details><summary>Hint 3</summary>
You do not need logarithms: run Bellman-Ford's relaxation directly on products ("is `best[u] * rate` bigger than
`best[v]`?").
</details>

## Approach

- **BFS** with a `HashSet` of visited currencies (`add` returns false if already seen).
- **Best rate:** Bellman-Ford from `src`: `best[src] = 1`; relax every quote up to `V-1` rounds; stop early when a
  round changes nothing; store `parent[v]` to rebuild the path.
- **Arbitrage:** super-source trick - start *every* currency at 1 and relax `V` times; if round `V+1` still
  improves something, a cycle with product > 1 exists.
- `BigDecimal.multiply(x, MathContext.DECIMAL64)` keeps 16 significant digits and is deterministic. Compare with
  `compareTo`.

## Complexity

- BFS O(V + E). Bellman-Ford O(V · E) per source (≈ 10^6 here). Arbitrage check O(V · E).

## Edge cases to say out loud

- `src == dst`: rate 1, path `[src]`.
- Unreachable target.
- Rounding: a cycle with product exactly 1 must not be flagged; with real quotes add a tolerance (fees) so
  noise in the last digit does not raise false alarms.

## Follow-up questions

- **Why not Dijkstra?** It assumes that extending a path never makes it better; with rates > 1 (negative log
  weights) that is false.
- **Many queries, few changes?** Precompute all pairs with Floyd-Warshall on products (O(V³) = 8·10^6) and refresh
  on quote updates; or, in practice, convert everything through a pivot currency (USD or EUR) - two hops max.
- **Should the broker route clients through 3-hop paths?** Each hop costs spread and execution risk; most brokers
  limit to direct or one pivot. The algorithm is useful to detect stale or wrong quotes (arbitrage = data problem).
- **Quotes change every millisecond.** Rates have a timestamp; reject paths using quotes older than N ms. The
  conversion itself is executed with the provider, and the client sees a firm quote with an expiry.
- **Where does the money logic go?** Convert amounts with the final rate and round once to the target currency's
  minor units (JPY has 0 decimals: use `Currency.getDefaultFractionDigits()`).

## Expected output of `main`

```text
Example 1:
  EUR->JPY: 162.0000 via EUR>USD>JPY
  GBP->JPY: 187.9200 via GBP>EUR>USD>JPY
  JPY->GBP: unreachable
  arbitrage=false
Example 2: arbitrage=true
```
