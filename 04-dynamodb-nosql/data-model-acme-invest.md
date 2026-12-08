# Acme Invest: single-table design for `order-service`

This is the worked example behind the snippets. Read it with
[`Keys.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/Keys.java) open: that
class is the only place where the key grammar is written down in code.

## 0. Scope and service boundary

One table, `acme-trading`, owned by **order-service**. "Single-table" here means one table per
service (per bounded context), not one table for the whole company. Other services never read it
directly. They consume `orders.v1`, which is fed from the table's stream (see README §7).

What lives here:

| Entity | Why it is in order-service |
|---|---|
| Account profile (projection) | Needed to validate orders (country, base currency, status) without a synchronous call. |
| Buying power per currency (`CASH#ccy`) | A **reservation projection**, not the ledger. The ledger (double-entry, reconciliation, statements) stays in portfolio-service on Aurora. This item is credited from ledger events and debited by order reservations, so placing an order needs no cross-service call. |
| Positions (projection) | Same idea for SELL orders: `availableQuantity` blocks shares while sell orders are open. |
| Orders | The aggregate this service owns. |
| Trades (fills) | Children of an order, consumed from `executions.v1`. |
| Idempotency keys | Exactly-once order placement for client retries. |

## 1. Access patterns first

You write this list **before** choosing a single key. Each row ends up as exactly one
GetItem/Query/TransactWrite on the table or on an index. If a row needs a Scan, the model is wrong.

| # | Access pattern | Who calls it | Frequency | Operation | Key condition |
|---|---|---|---|---|---|
| 1 | Get account profile | order validation | very high | GetItem (table) | `PK=ACCT#a, SK=PROFILE` |
| 2 | Account overview (profile + cash + positions) | app home screen | very high | Query (table) | `PK=ACCT#a` |
| 3 | Buying power in one currency | order validation | high | GetItem (table) | `PK=ACCT#a, SK=CASH#EUR` |
| 4 | All positions of an account | portfolio screen, sell validation | high | Query (table) | `PK=ACCT#a AND begins_with(SK,'POS#')` |
| 5 | One position | sell validation | high | GetItem (table) | `PK=ACCT#a, SK=POS#isin` |
| 6 | Place order idempotently, reserving cash or shares | `POST /orders` | high | TransactWriteItems | IDEMP put + CASH/POS update + ORDER put |
| 7 | Get order by id | everyone (fills reference orderId) | very high | GetItem (table) | `PK=ORDER#o, SK=ORDER` |
| 8 | Order with all its trades | order detail screen | medium | Query (table) | `PK=ORDER#o` |
| 9 | Trades of an order | reconciliation | low | Query (table) | `PK=ORDER#o AND begins_with(SK,'TRADE#')` |
| 10 | Orders of an account, newest first, date range, paginated | order history | high | Query (GSI1) | `GSI1PK=ACCT#a AND GSI1SK BETWEEN 'ORDER#from' AND 'ORDER#to~'`, descending |
| 11 | Open orders of an account | app, risk checks | high | Query (GSI2, sparse) | `GSI2PK=ACCT#a` |
| 12 | Trades of an account in a date range | statements, tax reports | low | Query (GSI1) | `GSI1PK=ACCT#a AND GSI1SK BETWEEN 'TRADE#from' AND 'TRADE#to~'` |
| 13 | Accounts holding an instrument | corporate actions (dividends, splits) | rare, large | Query (GSI1) | `GSI1PK=INSTR#isin` |
| 14 | All open orders of a trading day | end-of-day expiry of DAY orders | once a day | 16 Queries (GSI3, sparse, sharded) | `GSI3PK=OPEN#date#0..15` |
| 15 | Look up an idempotency key | order placement replay | medium | GetItem or condition failure | `PK=IDEMP#a#key, SK=IDEMP` |
| 16 | Update order status (state machine) | order/execution flows | high | UpdateItem + condition | `version = :read` or `status IN (...)` |
| 17 | Apply a fill exactly once | `executions.v1` consumer | high | TransactWriteItems | TRADE put (`attribute_not_exists`) + ORDER update + POS upsert |

Patterns deliberately **not** served by DynamoDB: "all orders over 10k EUR last quarter by country",
"top traded instruments this week", ad-hoc compliance queries. Those go to the analytics path
(stream or export to S3, then Athena or a warehouse). Saying this out loud in an interview is a strength,
not a weakness.

## 2. Item layout

### Base table

| PK | SK | entityType | Main attributes | GSI keys set |
|---|---|---|---|---|
| `ACCT#A123` | `PROFILE` | ACCOUNT | accountId, country, baseCurrency, status | none |
| `ACCT#A123` | `CASH#EUR` | CASH | currency, available, reserved, version | none |
| `ACCT#A123` | `CASH#USD` | CASH | ... | none |
| `ACCT#A123` | `POS#US0378331005` | POSITION | isin, quantity, availableQuantity, costBasis, currency | GSI1: `INSTR#US0378331005` / `ACCT#A123` |
| `ORDER#9f2c...` | `ORDER` | ORDER | orderId, accountId, isin, side, type, quantity, filledQuantity, limitPrice, currency, status, createdAt, version | GSI1: `ACCT#A123` / `ORDER#2026-12-08T09:30:00.000000Z#9f2c...`; while open also GSI2 and GSI3 |
| `ORDER#9f2c...` | `TRADE#2026-12-08T09:30:01.250000Z#T-77` | TRADE | tradeId, quantity, price, currency, executedAt | GSI1: `ACCT#A123` / `TRADE#2026-...#T-77` |
| `IDEMP#A123#c0ffee` | `IDEMP` | IDEMPOTENCY | orderId, requestHash, expiresAt (TTL) | none |

### Indexes

| Index | PK | SK | Projection | Contains | Why |
|---|---|---|---|---|---|
| GSI1 (overloaded) | `GSI1PK` | `GSI1SK` | ALL | orders and trades by account (`ACCT#a`), positions by instrument (`INSTR#isin`) | One index serves 3 patterns (10, 12, 13). The SK prefix (`ORDER#`, `TRADE#`, `ACCT#`) decides which entity a query returns. |
| GSI2 (sparse) | `GSI2PK` | `GSI2SK` | INCLUDE (fields of the open-orders widget) | only orders whose status is open | Pattern 11 without a filter expression; the index stays small because filled history is never in it. |
| GSI3 (sparse, sharded) | `GSI3PK` | `GSI3SK` | KEYS_ONLY | only open orders, spread over `OPEN#date#0..15` | Pattern 14 without one hot partition key for "all open orders today". |
| LSI | none | | | | See "Why no LSI" below. |

```mermaid
flowchart LR
    subgraph T["Base table acme-trading (PK, SK)"]
        direction TB
        A["ACCT#A123<br/>PROFILE | CASH#EUR | CASH#USD | POS#isin..."]
        O["ORDER#o1<br/>ORDER | TRADE#ts#t1 | TRADE#ts#t2"]
        I["IDEMP#A123#key<br/>IDEMP (TTL expiresAt)"]
    end
    subgraph G1["GSI1 overloaded (GSI1PK, GSI1SK), ALL"]
        G1A["ACCT#A123<br/>ORDER#ts#o1 | ORDER#ts#o2 | TRADE#ts#t1"]
        G1I["INSTR#isin<br/>ACCT#A123 | ACCT#B456"]
    end
    subgraph G2["GSI2 sparse: open orders"]
        G2A["ACCT#A123<br/>OPEN#ts#o2"]
    end
    subgraph G3["GSI3 sparse + write-sharded, KEYS_ONLY"]
        G3S["OPEN#2026-12-08#0 ... #15<br/>orderId"]
    end
    O -- "order item: GSI1PK/GSI1SK" --> G1A
    O -- "trade items: GSI1PK/GSI1SK" --> G1A
    A -- "position items" --> G1I
    O -- "only while status is open" --> G2A
    O -- "only while status is open" --> G3S
```

## 3. Design decisions and the reasoning behind them

**Orders get their own partition (`ORDER#o`) instead of living under `ACCT#a`.**
- Pattern 7 (by id) is the most frequent read and comes from services that only know the orderId
  (execution-service fills, cancels, support). With orders under `ACCT#a` it would need a GSI, which is
  eventually consistent. A fill handler doing a read-modify-write must not read stale state.
- Order + trades form a natural item collection (adjacency list), so pattern 8 is one Query.
- Account timelines are served by GSI1, where eventual consistency is fine (history screens).
- The cost: every order write also writes GSI1 (and GSI2/GSI3 while open). That is the usual price:
  **you pay at write time so reads are cheap and predictable.**

**Composite sort key `ORDER#<fixed-width-ts>#<orderId>`.**
- Timestamp first, so `BETWEEN` and `ScanIndexForward=false` give date ranges and newest-first.
- orderId appended so two orders in the same microsecond do not collide (GSI keys need not be
  unique, but a stable sort and a usable pagination cursor do).
- Fixed width matters: `Instant.toString()` prints `...:30Z` for whole seconds and `...:30.120Z` otherwise,
  and lexicographically `"30.120Z" < "30Z"`. `Keys.ts()` always prints 6 fraction digits.
- The upper bound `ORDER#<to>~` works because `~` (0x7E) sorts after every character used in ids.

**Sparse indexes instead of filter expressions.**
- "Open orders" as `Query GSI1 ... FILTER status IN (...)` reads and bills every historical order of
  the account, then throws most away. A sparse index only contains items that carry its key
  attributes, so the read is proportional to the answer.
- Leaving the index is just removing the attributes (`REMOVE GSI2PK, GSI2SK`) in the same write that sets
  the terminal status. It is atomic with the status change because it is the same item.

**Write sharding on GSI3.**
- Without sharding, every open order of a day shares `GSI3PK=OPEN#2026-12-08`. Each placement and each
  terminal transition writes that one GSI partition key: a hot key at market open. GSI write
  throttling also throttles the base-table writes that feed it.
- The shard is `crc32(orderId) % 16`: deterministic, so the same order always maps to the same shard
  and updates/removals hit the right key. The daily sweep runs 16 queries in parallel (virtual threads).
- 16 is a sizing decision: peak open-order writes per second divided by a comfortable per-partition
  budget. More shards spread writes further but mean more read fan-out.

**Idempotency items in their own partition, with TTL.**
- `IDEMP#a#key` keeps the account item collection (pattern 2) free of thousands of small items.
- TTL deletes them for free after 24h. TTL deletion is lazy (typically within days), so a reader that
  cares must compare `expiresAt` itself. Here an expired-but-present key just means the duplicate is
  still detected, which is the safe direction.

**Why no LSI.**
- An LSI must be created with the table and cannot be added later.
- With an LSI, an item collection (all items with one PK value) is capped at 10 GB.
- Adaptive capacity will not split item collections across partitions when the table has an LSI,
  so a hot account partition stays hot.
- What an LSI buys you is strongly consistent reads with an alternative sort order *within* one
  partition. No access pattern here needs that. GSIs are more flexible and can be added later.

**`availableQuantity` and `available` are stored, not derived.**
Condition expressions cannot do arithmetic. `quantity - reserved >= :q` is not valid. The value you
compare against must exist as an attribute, so the write that reserves also maintains it.

## 4. Writes, pattern by pattern

| Pattern | Write | Condition | Why |
|---|---|---|---|
| Place order | TransactWriteItems (3 items) | IDEMP `attribute_not_exists(PK)`; CASH `attribute_exists(PK) AND available >= :amt`; ORDER `attribute_not_exists(PK)` | All-or-nothing. The failing item's index in `CancellationReasons` tells you why (duplicate, insufficient funds, conflict). |
| Status transition | UpdateItem | `version = :read` (optimistic) or `status IN (:allowed)` | The first protects a read-modify-write. The second puts the business rule in the condition and needs no prior read. |
| Apply fill | TransactWriteItems (3 items) | TRADE `attribute_not_exists(PK)`; ORDER `version = :read` | The trade's deterministic key is the dedupe key. Without it, `ADD filledQuantity` would double-count on redelivery. |
| Expire DAY orders | Query GSI3 shards, then the normal cancel path | `status IN (...)` | The sweep and a late fill can race. The condition makes the loser fail cleanly. |
| Buying-power credit (ledger event) | UpdateItem `ADD available :delta` | `lastLedgerSeq < :seq` | Atomic counter made idempotent by remembering the last applied ledger sequence. |

## 5. What would change at 100x scale

- Very active accounts (market makers, bots) could make `ACCT#a` hot on GSI1. Options: shard the
  GSI1 partition key by month (`ACCT#a#2026-12`). Paginating across months is then the app's job.
- Corporate-action fan-out (pattern 13) for a very popular instrument returns millions of items.
  Move it to an export to S3 and run a batch job there, rather than paging a GSI.
- If cash had to be the ledger itself (not a projection), the 100-item transaction limit and the lack
  of SQL reconciliation would push it back to Aurora. See the decision guide in the README.
