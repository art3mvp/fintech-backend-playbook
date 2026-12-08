# Problem index

Target time = from reading the statement to a tested solution, talking out loud. If you need more than
1.5× the target, redo the problem two days later from a blank file.

Difficulty mix: 8 easy, 14 medium, 5 hard. Run `./verify.sh` to compile every solution with JDK 21 and compare its
output with the README.

| # | Problem | Pattern | Difficulty | Target time | Classic pattern it echoes |
|---|---|---|---|---|---|
| 01 | [First non-repeating trade id](problems/01-first-unique-trade-id/) | Hash map counting + queue | Easy | 15 min | first unique character in a stream |
| 02 | [Idempotent request filter](problems/02-idempotent-request-filter/) | Hash map + FIFO eviction | Easy | 15-20 min | logger rate limiter / dedup window |
| 03 | [Best single round trip](problems/03-best-single-round-trip/) | One pass, running minimum | Easy | 10-15 min | best time to buy and sell (one transaction) |
| 04 | [Best multiple round trips](problems/04-best-multiple-round-trips/) | Greedy | Easy | 10-15 min | buy and sell, unlimited transactions |
| 05 | [Ledger reconciliation](problems/05-ledger-reconciliation/) | Hash map + set difference | Easy | 15-20 min | diff of two lists |
| 06 | [Ticker normalisation](problems/06-ticker-normalisation/) | Grouping by canonical key | Easy | 15 min | group anagrams |
| 07 | [Price at timestamp](problems/07-price-at-timestamp/) | Binary search (floor) | Easy | 15 min | time-based key-value store |
| 08 | [Order state machine](problems/08-order-state-machine/) | State machine / simulation | Easy | 15-20 min | valid transitions |
| 09 | [Top-K traded instruments](problems/09-top-k-traded-instruments/) | Aggregation + heap | Medium | 20 min | top K frequent elements |
| 10 | [Merge trading sessions](problems/10-merge-trading-sessions/) | Intervals | Medium | 15-20 min | merge intervals |
| 11 | [Peak concurrent sessions](problems/11-peak-concurrent-sessions/) | Sweep line / heap | Medium | 20 min | meeting rooms II |
| 12 | [Price span](problems/12-price-span/) | Monotonic stack | Medium | 20 min | online stock span |
| 13 | [VWAP and moving average](problems/13-vwap-moving-window/) | Sliding window, running sums | Medium | 20-25 min | moving average from data stream |
| 14 | [Maximum drawdown](problems/14-max-drawdown/) | Running maximum | Medium | 15-20 min | max difference with order constraint |
| 15 | [Positions with average cost](problems/15-positions-average-cost/) | Map with composite key | Medium | 25 min | aggregation / simulation |
| 16 | [FIFO lot P&L](problems/16-fifo-lot-pnl/) | Queue simulation | Medium | 20-25 min | queue with partial consumption |
| 17 | [LRU quote cache](problems/17-lru-quote-cache/) | Design: map + linked list | Medium | 25-30 min | LRU cache |
| 18 | [Sliding-window rate limiter](problems/18-sliding-window-rate-limiter/) | Design: sliding log / token bucket | Medium | 25 min | hit counter / rate limiter |
| 19 | [FIX message parser](problems/19-fix-message-parser/) | String parsing + validation | Medium | 25-30 min | parse and validate input |
| 20 | [Batch job ordering](problems/20-batch-job-ordering/) | Topological sort | Medium | 25 min | course schedule |
| 21 | [Cash rebalancing](problems/21-cash-rebalancing-greedy/) | Heap + greedy | Medium | 25 min | greedy allocation |
| 22 | [Household account linking](problems/22-household-account-linking/) | Union-find | Medium | 20-25 min | accounts merge |
| 23 | [Max profit with k round trips](problems/23-max-profit-k-round-trips/) | DP (state machine) | Hard | 30-35 min | buy and sell with at most k transactions |
| 24 | [Order book matching engine](problems/24-order-book-matching-engine/) | Two heaps + lazy deletion | Hard | 40-45 min | order book / two heaps |
| 25 | [FX best rate graph](problems/25-fx-best-rate-graph/) | BFS + Bellman-Ford | Hard | 35-40 min | evaluate division / arbitrage detection |
| 26 | [Net settlement, minimum transfers](problems/26-net-settlement-min-transfers/) | Netting + backtracking vs greedy | Hard | 35-40 min | optimal account balancing |
| 27 | [Concurrent transfers without deadlock](problems/27-concurrent-transfers-no-deadlock/) | Lock ordering | Hard | 30-35 min | dining philosophers / bank transfer |

## By pattern

| Pattern ([patterns.md](patterns.md)) | Problems |
|---|---|
| Hash map counting / grouping | 01, 02, 05, 06, 09, 15 |
| Two pointers | 05 (follow-up: merge-join), 10 (follow-up) |
| Sliding window | 02, 03, 13, 18 |
| Prefix sums / difference array | 11 (follow-up), 14 |
| Sorting + greedy | 04, 10, 21, 26 |
| Intervals | 10, 11 |
| Stack / monotonic stack | 12 |
| Heap / top-K | 09, 11, 21, 24, 26 |
| Binary search | 07 |
| BFS / DFS, topological sort, shortest paths | 20, 25 |
| Union-find | 22 |
| Dynamic programming | 23, 26 (bitmask DP follow-up) |
| Design | 02, 17, 18, 24 |
| Simulation / state machine | 08, 15, 16, 24 |
| String parsing | 06, 19 |
| Concurrency | 18, 27 |

## Suggested order if you only have 10 hours

03 → 01 → 05 → 09 → 10 → 13 → 17 → 20 → 24 → 27. Then one mock from [mock-interviews.md](mock-interviews.md).
