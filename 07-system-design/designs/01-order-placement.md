# Design 01: Order placement and execution for a retail broker

> Prompt: "Design the system that lets retail clients of Acme Invest place, track and cancel stock
> orders. Orders are executed on external venues."

Code that implements the core of this design:
[OrderController.java](../snippets/src/main/java/com/acme/invest/order/api/OrderController.java),
[PlaceOrderService.java](../snippets/src/main/java/com/acme/invest/order/app/PlaceOrderService.java),
[OrderStatus.java](../snippets/src/main/java/com/acme/invest/order/domain/OrderStatus.java),
[Order.java](../snippets/src/main/java/com/acme/invest/order/domain/Order.java),
[V1__orders_idempotency_outbox.sql](../snippets/src/main/resources/db/migration/V1__orders_idempotency_outbox.sql),
[EventEnvelope.java](../snippets/src/main/java/com/acme/invest/common/events/EventEnvelope.java).

---

## 1. Clarifying questions (and the answers we assume)

| Question | Assumed answer |
|----------|----------------|
| Which instruments? | Stocks and ETFs on EU and US venues. No options, no margin, no short selling. |
| Order types? | MARKET and LIMIT; TIF DAY and GTC. Stops later (evolution). |
| Fractional / notional? | Quantity can be fractional (BigDecimal). Notional "buy EUR 100" handled by design 04's aggregation, not here. |
| How do we reach the market? | Via one executing broker over FIX; more venues later. |
| Account currency vs instrument currency? | Account cash in EUR; US stocks priced in USD, so an FX conversion is part of a buy. |
| Real-time status to the client? | Yes, in the app while open; push notification on fill when backgrounded. |
| What must never happen? | Duplicate order from one click, buying without cash, selling shares not owned, balance changed twice for one fill, lost order. |

## 2. Requirements

**Functional**
1. Place an order (market/limit, buy/sell, DAY/GTC) with immediate acknowledgement.
2. See order status and fills in real time; see order history.
3. Cancel an open order (best effort: it may fill before the cancel lands).
4. Reserve cash (buy) or shares (sell) so that concurrent orders cannot overspend.
5. Book fills into positions and cash exactly once; support partial fills.
6. Respect market hours, holidays and order expiry.

**Non-functional**
- **Correctness first:** exactly-once *effect* on balances and positions; no duplicates; full audit trail.
- **Availability:** 99.95% for order acceptance during market hours; degrade gracefully (read-only) rather than accept orders we cannot honour.
- **Latency:** p99 < 300 ms to *accept* an order (API response); NEW -> ROUTED typically < 200 ms; status update to client < 1 s after the fill reaches us.
- **Burst:** absorb 10x average at the market open.
- **Auditability:** reconstruct every state change with who/when/why for multi-year retention.

**Out of scope (say it):** margin, short selling, options, smart order routing across many venues, tax.

## 3. Estimates

From the README worked example:
- ~1.5 M orders/day, average ~50/s, **peak ~1.5 k orders/s** at the open on a busy day.
- ~2 k fills/s peak; ~30 k reads/s peak (status, history, portfolio).
- ~0.6 TB/year of order data; events ~9 GB/day on Kafka.
- Open orders at any time: say 5% of daily orders are GTC/limit still working -> ~100 k open orders.

**So what:** one PostgreSQL-compatible primary (Aurora) handles the order writes; shard later by `accountId`.
The read side needs its own model and a push channel. Kafka partitions: start with e.g. 24-48 per topic
keyed by orderId/accountId, sized for fills with headroom (check partition-count guidance in
[../../03-kafka-event-driven/](../../03-kafka-event-driven/)).

## 4. API

```http
POST   /v1/accounts/{accountId}/orders            Idempotency-Key: <uuid>   -> 202 Accepted, Location
GET    /v1/accounts/{accountId}/orders/{orderId}                            -> 200 order + fills
GET    /v1/accounts/{accountId}/orders?status=OPEN&cursor=...&limit=50      -> 200 page
DELETE /v1/accounts/{accountId}/orders/{orderId}  Idempotency-Key: <uuid>   -> 202 cancel requested
GET    /v1/accounts/{accountId}/order-events      (SSE / WebSocket)         -> stream of status changes
```

Request body (POST):
```json
{ "isin": "US0378331005", "side": "BUY", "type": "LIMIT", "quantity": "2.5",
  "limitPrice": "190.00", "priceCurrency": "USD", "timeInForce": "DAY" }
```

Design choices to say out loud:
- **202, not 201**: the order is durably *recorded*, not yet *validated* or *executed*. The body carries
  `status: NEW` and the orderId; the client follows the stream.
- **Idempotency-Key** mandatory on POST and DELETE; replay returns the same order with its current status.
  Different body with the same key -> 422. Missing key -> 400.
- **Cancel is a request**, hence 202: the order becomes CANCELLED only when the venue confirms.
- **Cursor pagination** on history (stable under inserts), not offset.
- Business rejections are `422 application/problem+json` with a stable `code` (MARKET_CLOSED,
  INSUFFICIENT_BUYING_POWER, INSTRUMENT_NOT_TRADABLE).

## 5. Data model

**order-service** (Aurora PostgreSQL), see the SQL file:
- `orders(order_id PK, account_id, isin, side, order_type, tif, quantity, limit_price, price_currency, status, filled_quantity, avg_fill_price, version, created_at...)`, index `(account_id, created_at DESC)`, partial index on open statuses.
- `idempotency_keys(account_id, idempotency_key) PK, request_hash, order_id`.
- `order_fills(order_id, fill_id) PK` - dedup of execution reports.
- `outbox(event_id PK, aggregate_id, event_type, payload jsonb)`.
- `processed_events(consumer, event_id) PK` - inbox for consumed events.

**portfolio-service** (separate DB; it is the owner of money and holdings):
- `cash_accounts(account_id, currency) PK, balance, reserved, version` - with `CHECK (reserved <= balance)` and `CHECK (reserved >= 0)`.
- `reservations(reservation_id = order_id PK, account_id, currency, amount, consumed, status ACTIVE|RELEASED|CONSUMED)`.
- `positions(account_id, isin) PK, quantity, reserved_quantity, avg_cost, version`.
- `ledger_entries(entry_id PK, journal_id, account_ref, currency/isin, amount, created_at)` - append-only, double-entry; `UNIQUE(source_type, source_id, leg)` so a fill cannot be booked twice.

**execution-service:**
- `venue_orders(order_id PK, cl_ord_id UNIQUE, venue, venue_order_id, send_state PENDING|SENT|ACKED, last_exec_report_seq)`.
- FIX session store (sequence numbers, message log) managed by the FIX engine.

Ownership rule: **only portfolio-service writes cash and positions**; order-service only knows what it was told.

## 6. High-level architecture

```mermaid
flowchart LR
    subgraph Client
      app[Mobile / web app]
    end
    app -->|HTTPS REST| gw[API gateway<br/>authN, rate limit]
    app <-->|WebSocket / SSE| stream[stream-gateway]
    gw --> os[order-service]
    os --- osdb[(Aurora PG<br/>orders, keys, outbox)]
    osdb -. CDC / outbox relay .-> k1[[orders.v1]]
    k1 --> ps[portfolio-service]
    ps --- psdb[(Aurora PG<br/>cash, positions, ledger)]
    psdb -. outbox .-> k2[[positions.v1]]
    k2 --> os
    k1 --> es[execution-service]
    es <-->|FIX| venue[(Executing broker / venue)]
    es -. outbox .-> k3[[executions.v1]]
    k3 --> os
    k3 --> ps
    k1 --> stream
    k3 --> ns[notification-service]
    pricing[pricing-service] -->|latest price + FX| os
    cal[(Market calendar<br/>reference data)] --> os
    recon[reconciliation jobs] --> os
    recon --> es
    recon --> ps
```

Reading the diagram in words:
1. order-service records the order (NEW) and `OrderPlaced` in one transaction.
2. portfolio-service consumes `OrderPlaced`, reserves cash or shares, emits `ReservationAccepted` or
   `ReservationRejected` on `positions.v1` (the topic carries cash and position events of portfolio-service).
3. order-service moves the order to VALIDATED (or REJECTED) and emits `OrderValidated`.
4. execution-service consumes `OrderValidated`, sends a FIX NewOrderSingle, emits `OrderRouted`, then
   `OrderFilled`/`OrderCancelled`/`OrderRejected` from execution reports on `executions.v1`.
5. order-service updates the order state machine; portfolio-service books fills into the ledger and
   consumes the reservation; notification-service and the stream gateway inform the client.

**Saga style:** order-service is the orchestrator in the sense that the **order state machine is the saga
state**: it decides the next step and the compensation. The steps are communicated with events rather
than synchronous calls, so no service's availability is multiplied into order acceptance.

## 7. Sequence diagrams

### Happy path with a partial fill

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant O as order-service
    participant K as Kafka
    participant P as portfolio-service
    participant E as execution-service
    participant V as Venue (FIX)
    C->>O: POST /orders (Idempotency-Key K1)
    O->>O: tx: claim K1, insert order NEW, outbox OrderPlaced
    O-->>C: 202 {orderId, status NEW}
    O->>K: OrderPlaced (relay)
    K->>P: OrderPlaced
    P->>P: tx: reserve 475.95 EUR (reservation_id = orderId), outbox ReservationAccepted
    P->>K: ReservationAccepted
    K->>O: ReservationAccepted
    O->>O: tx: NEW -> VALIDATED, outbox OrderValidated
    O->>K: OrderValidated
    K->>E: OrderValidated
    E->>E: tx: venue_orders PENDING (clOrdId)
    E->>V: NewOrderSingle(clOrdId)
    V-->>E: ExecReport New
    E->>K: OrderRouted
    V-->>E: ExecReport PartialFill(execId X1, 1.0 @ 189.90)
    E->>K: OrderFilled(fillId X1)
    K->>O: OrderFilled -> PARTIALLY_FILLED
    K->>P: OrderFilled -> ledger: +1.0 share, -cash, consume part of reservation
    V-->>E: ExecReport Fill(execId X2, 1.5 @ 189.95)
    E->>K: OrderFilled(fillId X2)
    K->>O: -> FILLED
    K->>P: book fill, release unused reservation
    O-->>C: stream: PARTIALLY_FILLED, then FILLED
```

### Insufficient funds (compensation not needed: nothing was reserved)

```mermaid
sequenceDiagram
    participant C as Client
    participant O as order-service
    participant P as portfolio-service
    C->>O: POST /orders
    O-->>C: 202 NEW
    O->>P: OrderPlaced (via Kafka)
    P->>P: conditional reserve fails (available < amount)
    P->>O: ReservationRejected(INSUFFICIENT_FUNDS) (via Kafka)
    O->>O: NEW -> REJECTED
    O-->>C: stream: REJECTED (reason)
```

### Venue rejects after reservation (compensation)

`VALIDATED/ROUTED -> REJECTED` emits `OrderRejected`; portfolio-service consumes it and **releases** the
reservation (idempotent: releasing a RELEASED reservation is a no-op).

## 8. Deep dives

### 8.1 Idempotent API

- Client generates the key per user intent (one tap on "Buy" = one key) and reuses it on every retry.
- Server: `INSERT INTO idempotency_keys ... ON CONFLICT DO NOTHING` in the **same transaction** as the
  order and the outbox row. A concurrent duplicate blocks on the unique index until the first commits,
  then replays. No "in-progress" state exists, so no 409 path is needed.
- Store a **hash of the canonical request**: same key + different body is a client bug -> 422.
- Replay returns the **current** order state (it may already be FILLED).
- Retention: longer than the longest client retry window (mobile apps retry after reconnect; 24-72 h).
- Synchronous rejections (market closed) roll back the key claim, so nothing is stored and a retry is
  re-evaluated: correct, because no side effect happened.
- This protects the edge. Internal hops have their own idempotency: reservation keyed by orderId, fills
  keyed by venue execId, consumers deduplicated by eventId.

### 8.2 Cash reservation

What to reserve:
- **Limit buy:** `quantity x limitPrice + estimated fees`, converted to account currency with the current
  FX rate **plus an FX buffer** (the rate can move before the fill).
- **Market buy:** `quantity x currentAsk x (1 + buffer)`; buffer by volatility class (e.g. a few percent).
  If there is no fresh price (pricing down, instrument halted), **reject market orders**: fail safe.
- **Sell:** reserve `quantity` of the position (`reserved_quantity`), so two sells cannot oversell.

How to reserve atomically (portfolio-service, one transaction):
```sql
-- 1) idempotency: reservation id = order id
INSERT INTO reservations (reservation_id, account_id, currency, amount, consumed, status)
VALUES (:orderId, :accountId, 'EUR', :amount, 0, 'ACTIVE')
ON CONFLICT (reservation_id) DO NOTHING;
-- if 0 rows: already processed -> re-emit the stored outcome, stop.

-- 2) conditional update: succeeds only if enough free cash, no read-then-write race
UPDATE cash_accounts
SET reserved = reserved + :amount, version = version + 1
WHERE account_id = :accountId AND currency = 'EUR'
  AND balance - reserved >= :amount;
-- 0 rows -> mark reservation REJECTED, outbox ReservationRejected
-- 1 row  -> outbox ReservationAccepted
```
The conditional update is the key line: the database checks and applies in one atomic statement, so
two concurrent orders cannot both pass the check. No distributed lock, no SELECT-then-UPDATE race.

**Consumption on fills:** each fill books the real cost (price x qty + fees, at the actual FX rate), and
reduces `reserved` by the **reserved share** of that fill (pro rata). At a terminal state (FILLED,
CANCELLED, REJECTED) the remainder is released. If the actual cost exceeds the reservation (FX moved
more than the buffer), the ledger still books it: the client's free cash goes down; if cash would go
negative, that is a monitored exception handled by operations, which is exactly why the buffer exists.

### 8.3 Exactly-once effect on balances

Delivery between services is at-least-once (outbox relay retries, consumer restarts before committing
offsets). The effect on money must be exactly once:

1. Each fill has a stable id from the venue (FIX `ExecID`), carried as `fillId`.
2. portfolio-service books a fill as one **journal** of double-entry ledger lines in **one transaction**,
   with a unique key on `(source_type='FILL', source_id=fillId, leg)`, plus the cash/position update and
   the outbox event.
3. A redelivered fill hits the unique key -> the transaction is a no-op -> the consumer commits the offset.
4. Consumer offsets are committed **after** the DB transaction. Crash in between = redelivery = no-op.

Why not rely on Kafka transactions? They give exactly-once for read-process-write **within Kafka**. Our
side effect is a database write, so we need idempotency at the database anyway. Kafka EOS is still
useful for pure stream processing (design 02).

Balance = sum of ledger entries; `cash_accounts.balance` is a materialised projection updated in the same
transaction and **reconciled** nightly against the ledger sum and against the bank/custodian.

### 8.4 Order state machine and ordering

- Events for one order share the Kafka key `orderId` -> one partition -> processed in order.
- Still, events from *different producers* (portfolio-service vs execution-service) can arrive in any
  relative order. The **state machine** is the guard: `OrderStatus.canTransitionTo` rejects illegal moves.
  A fill arriving for an order still in VALIDATED (because `OrderRouted` is late) is legal to apply in
  practice; a real model either allows VALIDATED -> PARTIALLY_FILLED/FILLED or buffers the fill until
  ROUTED. In our snippet the transition table requires ROUTED first, so the consumer **parks** the early
  fill (retry topic with short delay) instead of dropping it. Say which you prefer and why: allowing the
  transition is simpler and loses nothing because the venue is the source of truth.
- Optimistic locking (`version`) protects against two consumer instances racing during a rebalance.

### 8.5 Order status to the client

- **Write path:** order-service publishes every state change on `orders.v1` (with `aggregateVersion`).
- **Push:** the stream gateway (WebSocket or SSE) subscribes to `orders.v1`, keeps a map
  `accountId -> connections`, and forwards events to connected sessions. Instances route by
  `accountId` (consistent hashing at the LB, or each instance consumes all and filters; at ~2 k events/s
  either works).
- **Recovery:** the client sends its last seen version per order on reconnect, or simply re-fetches
  `GET /orders?status=OPEN` and then applies stream events with version > snapshot version. Push is an
  optimisation; the GET is the truth.
- **Backgrounded app:** notification-service sends a push for fills/rejections (user preferences apply,
  design 03).
- SSE vs WebSocket: SSE is enough for server -> client status (HTTP-friendly, auto-reconnect with
  `Last-Event-ID`); WebSocket if the same connection also carries prices and client messages (design 02).

### 8.6 Market hours

- `MarketCalendar` reference data per venue (MIC): sessions, auctions, half-days, holidays, time zone.
  Cached in memory, refreshed daily, versioned.
- Policy when closed (product decision, make it explicit): reject, or accept and **queue for the open**
  (status NEW/VALIDATED with "pending market open"). Queueing creates an open burst: everybody's overnight
  orders hit the venue at once. Execution-service drains the queue with a rate limit towards the venue.
- **DAY expiry:** the venue expires DAY orders at session end and sends execution reports; we process them
  like cancels (release reservation). For orders we hold ourselves (queued, broker-held stops), an expiry
  job runs per venue at session end, by venue time zone, idempotently.
- **GTC:** survives across days; corporate actions (splits) may require cancelling it.

### 8.7 Partial fills

- Each fill updates `filledQuantity` and the volume-weighted average price (see `Order.applyFill`).
- A cancel after a partial fill cancels only the remainder: final status CANCELLED with filled quantity > 0
  (the UI must show "partially filled, rest cancelled").
- Fees: decide per order (charged once, at first fill or at terminal state) vs per fill. Per order is more
  client-friendly; it means the fee is booked when the order reaches a terminal state or at first fill
  with a single unique key `(FEE, orderId)`.
- Overfill (sum of fills > quantity) is impossible in theory and must raise an alarm in practice
  (`CHECK (filled_quantity <= quantity)` as last line of defence).

### 8.8 Talking to the venue (FIX) without losing or duplicating orders

- `clOrdID` = a deterministic id derived from orderId (plus a counter for cancel/replace). The venue
  rejects a duplicate `clOrdID`, so re-sending the same order is safe on that side.
- Before sending, execution-service records `send_state = PENDING`. After a crash, orders in PENDING are
  **not blindly re-sent**: send an `OrderStatusRequest` for the clOrdID first. Unknown outcome is a state,
  not an error.
- FIX sessions have sequence numbers and resend requests: after reconnect, missed execution reports are
  replayed by the counterparty, which is why fill processing must be idempotent.
- End of day: **trade reconciliation** against the executing broker's drop copy / statement. Breaks are
  investigated by operations.

## 9. Failure scenarios: "what happens if X dies here?"

| # | Failure | What happens | Why it is safe / what we do |
|---|---------|--------------|------------------------------|
| 1 | order-service pod dies **before** commit | Client times out, retries with same key | First tx rolled back; retry creates the order once |
| 2 | Pod dies **after** commit, before response | Client retries | Key exists, hash matches -> replay the order |
| 3 | Outbox relay / CDC down | Orders stay NEW | No loss (rows in outbox). Alert on outbox lag; clients see "pending". On market-hours SLO breach: stop accepting orders (fail closed) |
| 4 | Kafka broker loss | Producers and consumers fail over to other replicas | Replication factor 3, `acks=all`, min in-sync replicas (see ../../03-kafka-event-driven/) |
| 5 | portfolio-service down | Orders accumulate in NEW | Consumer catches up on restart. Optional timeout: orders not validated within N minutes during market hours are REJECTED with reason; `OrderRejected` follows `OrderPlaced` on the same partition, so a late reservation is released right after |
| 6 | portfolio-service crashes after reserving, before committing offset | Redelivery of OrderPlaced | Reservation insert conflicts -> re-emit stored outcome; no double reservation |
| 7 | execution-service dies after sending to the venue, before recording ACK | Order is PENDING in venue_orders | On restart: OrderStatusRequest; never send with a new clOrdID |
| 8 | FIX session drops mid-fill | Missing execution reports | Resend on reconnect by sequence number; fills deduped by execId |
| 9 | Venue never answers | Order stuck in ROUTED | Timeout -> status request -> escalate; dashboard of stuck orders by age |
| 10 | Duplicate fill (same execId) | Arrives twice | Unique key in order_fills and ledger -> no-op |
| 11 | Fill for an unknown order | Cannot match | Quarantine table + alert; never drop: the venue says we own shares |
| 12 | Pricing down | No fresh price for market buy reservation | Reject market orders with clear code; limit orders continue |
| 13 | Aurora primary fails | Failover to a replica (tens of seconds, check current docs) | API returns 503 during failover; clients retry with same key; idempotency makes it safe |
| 14 | Whole region fails | Order acceptance unavailable | Warm standby in a second region; RPO > 0 with async replication, so after failover reconcile with venue and ledger before reopening; decide explicitly (ADR) |
| 15 | Bad deploy corrupts state transitions | Wrong statuses | Canary + feature flags; the event log allows replay into a fixed projection |
| 16 | Stream gateway down | Clients miss live updates | App falls back to polling GET; push notifications still flow |

## 10. Trade-offs considered and rejected

| Option | Why rejected (or when it would win) |
|--------|-------------------------------------|
| Synchronous chain: API -> portfolio (reserve) -> execution (route) | Availability multiplies (three 99.9% services ~ 99.7%), latency adds up, a timeout leaves an unknown reservation. Wins if reservation lives in the same DB as orders (then it is a local transaction) |
| Distributed transaction (2PC/XA) across services | Blocking coordinator, poor support across managed services and Kafka, couples availability. Sagas + idempotency + reconciliation are the industry pattern |
| order-service owns cash | Breaks single ownership of money; every other flow (deposits, dividends, fees) would have to go through orders |
| Event sourcing for orders | Audit for free and replay, but heavier tooling, snapshots, schema evolution of events forever. The outbox already gives an event history; state table + events is enough |
| DynamoDB for orders | Viable (conditional writes, transactions on few items). Chose Aurora for multi-row atomicity (key + order + outbox), ad-hoc operational queries, and because the write rate fits one primary |
| Polling only for status | Simpler, but 30 k reads/s mostly asking "anything new?". Push reduces load and latency; polling stays as fallback |
| Caching buying power for the decision | Fast but wrong under concurrency. Cache is used only for an advisory pre-check |
| Choreography without a clear owner | Each service reacts to others; nobody owns "where is this order?". Order state machine as the saga state is easier to operate |

## 11. Evolution

- **10x volume:** shard order-service and portfolio-service by `accountId` (co-locates an account's orders
  and cash); more partitions; pre-scale before the open (scheduled scaling) because autoscaling reacts too late.
- **Stop orders held by the broker:** reuse the price-matching engine from design 03 with stricter latency
  and an audit trail of the triggering price.
- **Multiple venues / smart order routing:** execution-service becomes a router with venue adapters; best
  execution evidence (quotes at decision time) stored per order.
- **New asset classes (crypto, bonds, funds):** different lifecycles (funds: NAV once a day, no limit price).
  Keep a generic order core; product-specific state machines behind a sealed type.
- **Ledger service:** extract the double-entry ledger from portfolio-service when more products book money.
- **New country:** see [../evolving-architectures.md](../evolving-architectures.md) (data residency, local
  venues, currencies, per-country rules).

## 12. Two-minute spoken summary

> "Clients place orders through a REST endpoint that requires an idempotency key. Order-service records the
> key, the order in state NEW and an OrderPlaced event in one database transaction and returns 202, so a
> retry can never create a second order and an order can never exist without its event. The rest is a saga
> driven by the order state machine. Portfolio-service, the only owner of cash and positions, reserves cash
> with a single conditional update keyed by orderId, so concurrent orders cannot overspend and redelivery
> cannot double-reserve. Order-service moves the order to VALIDATED, execution-service sends it over FIX with a
> deterministic client order id and publishes routing and fills. Fills are booked as double-entry ledger
> entries with the venue's execution id as a unique key, which gives an exactly-once effect on balances on
> top of at-least-once delivery. The client follows status over SSE or WebSocket with GET as the fallback,
> and a push notification when the app is in the background. Market hours come from a versioned calendar;
> closed-market orders are rejected or queued by policy, and DAY orders expire per venue time zone. For
> failures, the rules are: outbox for every publish, dedup on every consume, timeouts treated as unknown
> outcomes resolved by status queries, and reconciliation with the venue and custodian every day. Peak is
> about 1.5 thousand orders per second, so one relational primary is enough today; at 10x I'd shard by
> account id, which keeps an account's orders and cash together."
