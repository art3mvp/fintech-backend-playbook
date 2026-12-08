# 04 - Event-driven patterns for a broker platform

[Back to README](README.md)

Code for this chapter:
[outbox entity](snippets/src/main/java/com/acme/invest/order/outbox/OutboxEvent.java),
[outbox writer](snippets/src/main/java/com/acme/invest/order/outbox/OutboxWriter.java),
[polling relay](snippets/src/main/java/com/acme/invest/order/outbox/OutboxRelay.java),
[outbox SQL](snippets/src/main/resources/db/migration/V1__order_outbox.sql),
[Debezium connector](snippets/connect/debezium-outbox-connector.json),
[place-order service](snippets/src/main/java/com/acme/invest/order/OrderCommandService.java),
[saga orchestrator](snippets/src/main/java/com/acme/invest/order/saga/PlaceOrderSaga.java),
[saga messages](snippets/src/main/java/com/acme/invest/order/saga/SagaMessages.java),
[saga SQL](snippets/src/main/resources/db/migration/V3__place_order_saga.sql),
[event envelope](snippets/src/main/java/com/acme/invest/common/events/EventEnvelope.java),
[Avro v1](snippets/src/main/avro/ExecutionReported.v1.avsc) / [v2](snippets/src/main/avro/ExecutionReported.v2.avsc)

---

## 1. The dual-write problem

`order-service` must (a) insert the order in PostgreSQL and (b) publish `OrderPlaced`. Two systems,
no shared transaction:

| Order of operations | Failure | Result |
|---|---|---|
| DB commit, then `send()` | crash/timeout after commit | order exists, nobody knows (cash never reserved, client sees "pending" forever) |
| `send()`, then DB commit | DB commit fails | event announces an order that does not exist |
| `send()` inside `@Transactional` | DB rollback after send | same as above |

Retries do not fix it: the process can die between the two steps. 2PC/XA with Kafka is not
supported in practice. The fix is to make it **one write**.

---

## 2. Transactional outbox

Write the event into an `outbox_event` table **in the same local transaction** as the business
change. A separate process (relay) reads the table and publishes to Kafka. The DB transaction is
the single source of truth: if the order exists, its event exists; the relay guarantees it is
eventually published (at-least-once).

```mermaid
sequenceDiagram
    autonumber
    participant API as REST API
    participant OS as order-service
    participant DB as PostgreSQL (orders + outbox_event)
    participant R as Relay (polling or Debezium)
    participant K as Kafka orders.v1
    participant P as portfolio-service

    API->>OS: POST /orders (Idempotency-Key)
    OS->>DB: BEGIN
    OS->>DB: INSERT orders
    OS->>DB: INSERT outbox_event (OrderPlaced, eventId, key=accountId)
    OS->>DB: INSERT outbox_event (ReserveCash command)
    OS->>DB: COMMIT
    OS-->>API: 202 Accepted (orderId)
    loop every 200 ms / on WAL change
        R->>DB: SELECT unpublished ORDER BY seq (advisory lock, SKIP LOCKED)
        R->>K: send(key=accountId, headers, payload)
        K-->>R: ack (acks=all)
        R->>DB: UPDATE published_at
    end
    K->>P: deliver OrderPlaced (may be duplicated)
    P->>P: dedup on eventId, apply
```

### 2.1 Polling relay vs CDC (Debezium)

| | Polling relay ([`OutboxRelay`](snippets/src/main/java/com/acme/invest/order/outbox/OutboxRelay.java)) | CDC with Debezium ([connector](snippets/connect/debezium-outbox-connector.json)) |
|---|---|---|
| How | scheduled `SELECT ... WHERE published_at IS NULL` | reads the DB write-ahead log (PostgreSQL logical replication) |
| Latency | poll interval (100 ms - 1 s) | low, near real time |
| DB load | constant queries + updates | reads WAL only; no UPDATE of rows |
| Ordering | by `seq`; needs a single active relay | commit order from the WAL |
| Infra | none beyond the app | Kafka Connect cluster (or MSK Connect), replication slot |
| Failure mode | relay down = events delayed | connector down = **WAL retained**, disk can fill: monitor slot lag |
| Best for | moderate volume, small teams | high volume, many services, platform team available |

Debezium's **Outbox Event Router** SMT routes each row to a topic (here from the `topic` column),
uses `message_key` as the Kafka key and `event_id` as an id header. The router expects inserts
only: with CDC you do **not** update `published_at`; you purge old rows separately.

### 2.2 Details that make the outbox correct

- **Ordering**: rows for one aggregate are ordered by `seq`; the row lock on the order serializes
  concurrent changes of one order. Multiple relay instances would reorder same-key events, hence the
  PostgreSQL advisory lock (one active relay) or leader election (ShedLock). CDC preserves commit order.
- **Stop at the first failure** in a batch: marking later rows as published while an earlier one
  failed lets a newer event overtake an older one for the same key.
- **Aggregate version** in each event lets consumers detect and drop stale/out-of-order events even
  if something upstream misbehaves.
- **Serialize at write time**: the stored JSON is exactly what will be published, even if the code
  changes before the relay runs.
- **Housekeeping**: delete or partition-drop published rows; a growing outbox slows the relay query.
- **Monitoring**: "oldest unpublished row age" is the outbox's lag metric. Alert on it.

---

## 3. Inbox (idempotent receiver)

Mirror image on the consumer side: record each received `eventId` in a `processed_event` (inbox)
table in the same transaction as the effect; duplicates hit the primary key and are skipped. See
[03-consumer-and-errors.md, section 4](03-consumer-and-errors.md#4-the-idempotent-consumer-with-a-dedup-table).

A fuller inbox variant stores the whole message first (fast ack), then a worker processes inbox rows
in order. That decouples Kafka consumption from slow processing and gives you a replayable local
log, at the cost of another table and worker.

---

## 4. Sagas: long-running business transactions without 2PC

Placing a BUY order touches three services with their own databases: reserve cash
(portfolio-service), execute at the venue (execution-service), settle (portfolio-service). There is
no distributed ACID transaction. A **saga** is a sequence of local transactions, each publishing a
message that triggers the next, with **compensating actions** that semantically undo earlier steps
if a later one fails.

### 4.1 Choreography vs orchestration

| | Choreography | Orchestration |
|---|---|---|
| Control | each service reacts to others' events (`OrderPlaced` -> portfolio reserves -> `CashReserved` -> execution routes ...) | one orchestrator (in order-service) sends commands and waits for replies |
| Coupling | services know each other's events; flow logic spread across services | services only know their own commands; flow logic in one place |
| Visibility | flow exists only implicitly; hard to answer "where is order X?" | saga state table answers it directly |
| Change | adding a step touches several services | change the orchestrator |
| Risk | cyclic dependencies, "event spaghetti" | orchestrator becomes a god service if it absorbs domain logic |
| Good for | 2-3 steps, stable flows | money flows with compensations, timeouts and audit needs |

Acme Invest uses **orchestration** for order placement: the flow has a pivot, timeouts (market
close), partial fills and regulatory audit needs. Notifications and analytics stay **choreographed**
(they just listen to `orders.v1`).

### 4.2 The PlaceOrder saga

```mermaid
sequenceDiagram
    autonumber
    participant O as order-service<br/>(orchestrator + outbox)
    participant P as portfolio-service
    participant E as execution-service
    participant V as Venue

    O->>P: ReserveCash(orderId, accountId, amount)  [portfolio.commands.v1]
    alt enough buying power
        P-->>O: CashReserved  [order-saga.replies.v1]
        O->>E: ExecuteOrder  [execution.commands.v1]
        E->>V: new order (clientOrderId = orderId)
        V-->>E: fills (partial / full) or reject
        alt filled (fully or partially at expiry)
            E-->>O: OrderExecuted(filledQty, avgPrice, fees)
            O->>P: SettleTrade (consume reservation, release remainder, credit position)
            alt booked
                P-->>O: TradeSettled -> saga COMPLETED
            else booking fails
                P-->>O: SettlementFailed -> NEEDS_ATTENTION (forward recovery, ops)
            end
        else rejected / expired with nothing filled
            E-->>O: ExecutionFailed
            O->>P: ReleaseCash  (compensation)
            P-->>O: CashReleased -> order REJECTED, saga COMPENSATED
        end
    else insufficient funds
        P-->>O: CashReservationFailed -> order REJECTED (nothing to undo)
    end
```

State machine (persisted in `place_order_saga`):

```mermaid
stateDiagram-v2
    [*] --> RESERVING_CASH
    RESERVING_CASH --> EXECUTING: CashReserved
    RESERVING_CASH --> REJECTED: CashReservationFailed / timeout
    EXECUTING --> SETTLING: OrderExecuted
    EXECUTING --> COMPENSATING: ExecutionFailed
    COMPENSATING --> COMPENSATED: CashReleased
    SETTLING --> COMPLETED: TradeSettled
    SETTLING --> NEEDS_ATTENTION: SettlementFailed / timeout
    COMPLETED --> [*]
    REJECTED --> [*]
    COMPENSATED --> [*]
```

### 4.3 What makes a saga production-grade

- **Pivot transaction**: execution at the venue is the point of no return. Before it, failures are
  compensated (release cash). After it, the trade happened in the real market; "compensating" would
  mean selling the shares again (market risk for the client). Steps after the pivot must be
  **retriable** until they succeed (forward recovery), with an operations queue for exceptions.
- **Semantic compensation**, not rollback: `ReleaseCash` is a new business action, visible in the
  ledger. Compensations must be idempotent and commutative with late messages (a `CashReserved` that
  arrives after the timeout fired).
- **Isolation anomalies**: sagas are ACD, not ACID. Other transactions see intermediate states
  (reserved cash). Countermeasures: *semantic locks* (status `RESERVED` that other flows respect),
  commutative updates, re-reading values before the pivot.
- **Timeouts**: each step has a deadline (`step_deadline`), scanned by a scheduler. A missing
  `CashReserved` after 30 s triggers a retry or rejection; an order still working at market close
  gets a cancel command.
- **Idempotency everywhere**: commands carry ids; handlers dedup; the orchestrator ignores replies
  that do not match the current step (duplicate or late).
- **Outbox for every command**: the orchestrator's state change and the next command are one local
  transaction ([`PlaceOrderSaga.send`](snippets/src/main/java/com/acme/invest/order/saga/PlaceOrderSaga.java)).
- **Correlation**: every command/reply carries the `correlationId` of the original request and a
  `causationId` pointing at the message that triggered it; you can rebuild the full causal chain in
  logs and traces.
- **Reconciliation**: an end-of-day job compares venue execution reports, positions and cash. The
  saga makes inconsistencies rare; reconciliation makes them visible.

Frameworks (Temporal, Camunda/Zeebe, AWS Step Functions) offer durable orchestration with timers and
retries built in. A hand-written orchestrator like the snippet is fine for one or two flows; with
many long-running flows a workflow engine usually pays off.

---

## 5. Event types: notification vs state transfer vs sourcing

| Style | Payload | Consumer needs to call back? | Example |
|---|---|---|---|
| **Event notification** | minimal: "order 123 changed" | yes, to get details | `OrderStatusChanged(orderId)` |
| **Event-carried state transfer (ECST)** | the relevant state | no; consumer keeps its own copy | `OrderPlaced(orderId, accountId, isin, side, qty, limit, estimatedCost)` |
| **Event sourcing** | events **are** the source of truth; state is derived by replaying them | n/a | `CashDeposited`, `CashReserved`, `CashReleased` building the cash ledger |

Trade-offs:
- Notification keeps events tiny and data fresh, but couples consumers to the producer's API
  availability and creates load spikes (N consumers x 1 callback per event).
- ECST decouples availability (consumers work when order-service is down) and is the default for
  Acme Invest. Costs: larger events, data duplication, eventual consistency, and the payload becomes
  a public contract you must evolve carefully.
- Event sourcing gives a perfect audit trail and temporal queries ("cash balance at 15:00
  yesterday") which regulators like, but adds complexity: snapshots, upcasting old events, rebuilding
  projections, GDPR on immutable history. Use it for a ledger-like core (cash, positions), not for
  every CRUD entity. Kafka is a good **transport** for event-sourced events, but usually not the
  event store itself (no per-aggregate queries, no optimistic concurrency on append).

---

## 6. CQRS read models

Separate the write model (order-service with invariants and a normalized schema) from read models
optimized for queries, built by consuming events:
- "My orders" screen: a denormalized table or DynamoDB item per account, fed by `orders.v1`.
- Portfolio valuation: positions (from `executions.v1`) joined with last prices (`prices.v1`).

Trade-offs: fast and scalable reads, independent storage per query need; but **eventual
consistency** (the client may not see the order it just placed). Mitigations: return the created
resource from the command, read-your-writes from the write model for the next few seconds, or
display "pending" until the projection catches up (projection lag is a metric). Read models are
disposable: you can rebuild them by replaying the topic, which requires enough retention or a
compacted snapshot topic.

---

## 7. Claim check

Kafka handles small records best (the default max message size is about 1 MB; raising it hurts
batching and memory). For a large payload (end-of-day trade confirmations PDF, a bulk corporate-actions
file) store the payload in **S3** and publish a small event with a reference:
`ConfirmationGenerated(accountId, s3Uri, sha256, sizeBytes)`.

Mind: S3 object lifecycle must outlive topic retention + replays, access control is now in two
places, and the consumer needs S3 access. Encrypt the object (SSE-KMS) and keep personal data out of
the event itself.

---

## 8. Compacted topics as a changelog / state distribution

`positions.v1` is compacted with key `accountId|isin`: it always contains the latest position per
key. Uses:
- A new service bootstraps its local view by reading from offset 0; no bulk REST export needed.
- Kafka Streams `KTable`/`GlobalKTable` load it as a table for joins.
- Reference data (instrument master, FX rates) distributed the same way.

Rules: the key **is** the identity; publish full state (not deltas) per record; a tombstone (null
value) deletes; consumers must handle duplicates of the latest value (compaction is lazy).

---

## 9. Request-reply over Kafka, and why to avoid it

Spring offers `ReplyingKafkaTemplate`: send to a request topic with a correlation id, wait on a
reply topic. It works, but:
- You rebuild synchronous coupling on top of an asynchronous system: the caller still blocks and
  still fails when the callee is down, now with more moving parts.
- Replies must reach the right instance (reply partition per instance or filtering), complicating
  scaling.
- Latency is worse than HTTP/gRPC (batching, polling).

Use HTTP/gRPC for queries that need an immediate answer (pricing-service quote). Use Kafka for
commands whose result can arrive later as an event (the saga's command/reply topics are asynchronous:
the orchestrator persists state and does **not** block a thread waiting for the reply).

---

## 10. Event versioning and schema evolution

### 10.1 Formats

| | Avro | Protobuf | JSON Schema | Plain JSON (no registry) |
|---|---|---|---|---|
| Size | compact binary, schema not in message (id only) | compact binary | text | text |
| Evolution rules | well defined (defaults required) | field numbers; all fields optional in proto3 | weak (open/closed content models) | none enforced |
| Codegen in Java | yes | yes | optional | records + Jackson |
| Typical | Kafka-native shops, Confluent ecosystem | gRPC shops, polyglot | teams that want readable payloads with validation | prototypes, internal low-risk topics |

### 10.2 Schema Registry and compatibility modes

The producer serializer registers/looks up the schema under a **subject** (default
`<topic>-value`), and prefixes each message with the schema id. Consumers fetch the writer schema
by id and resolve it against their reader schema. The registry rejects a new schema version that
violates the subject's compatibility mode **at registration time**, which turns a production
incident into a CI failure (pair it with `auto.register.schemas=false` in production, register from CI).

| Mode | New schema can... | Deploy order | Allowed (Avro) |
|---|---|---|---|
| `BACKWARD` (Confluent default) | read data written with the previous schema | **consumers first** | add field **with default**, remove field |
| `FORWARD` | be read by consumers on the previous schema | **producers first** | add field, remove field **with default** |
| `FULL` | both | any order | add/remove fields **with defaults** only |
| `*_TRANSITIVE` | ...against **all** previous versions, not just the last | | same rules, stronger |
| `NONE` | anything | coordinated big bang | avoid for shared topics |

Acme Invest uses `FULL_TRANSITIVE` for money topics: producers and consumers deploy independently
and a consumer can replay a year of history. AWS Glue Schema Registry offers equivalent modes
(BACKWARD, FORWARD, FULL and their "_ALL" transitive variants); check names in its docs.

### 10.3 The `ExecutionReported` v1 -> v2 example

[v2](snippets/src/main/avro/ExecutionReported.v2.avsc) adds two fields:

```json
{ "name": "venueMic", "type": ["null", "string"], "default": null },
{ "name": "liquidity", "type": { "type": "enum", "name": "Liquidity",
  "symbols": ["UNKNOWN", "MAKER", "TAKER"], "default": "UNKNOWN" }, "default": "UNKNOWN" }
```

- **v2 reader, v1 data** (backward): fields missing in the data take their defaults (`null`, `UNKNOWN`).
- **v1 reader, v2 data** (forward): unknown fields are ignored.
- So the change is FULL-compatible.

Changes that **break** and what to do instead:

| Breaking change | Why | Instead |
|---|---|---|
| Rename `quantity` -> `qty` | old readers cannot find the field | add `qty` with default, deprecate `quantity`, remove later (or Avro aliases, reader-side only) |
| Change `price` from decimal to string | no type promotion exists | new field `priceText`, migrate |
| Add required field without default | v2 reader cannot read v1 data | give it a default |
| Add enum symbol without enum default | old readers fail on the unknown symbol | declare an enum default from day one |
| Change semantics (price now includes fees) | schema says compatible, meaning is not | new field or new event type; schemas cannot catch semantic breaks |

Truly incompatible change: publish a new topic version (`executions.v2`), **dual-publish** from the
producer (outbox writes both), migrate consumers one by one, retire v1 after retention. The `.v1`
in topic names exists for this day.

### 10.4 Protobuf and JSON specifics (short)

- Protobuf: never reuse or renumber a field tag; `reserved` removed tags and names; adding a new
  message type to a file can affect compatibility checks (Confluent recommends
  `BACKWARD_TRANSITIVE` for Protobuf).
- JSON without a registry: use a tolerant reader (`FAIL_ON_UNKNOWN_PROPERTIES=false`, which Spring
  Boot's ObjectMapper already sets), never remove fields consumers might use, version in the envelope
  (`schemaVersion`), and contract tests (see [07-testing-and-contracts.md](07-testing-and-contracts.md)).

---

## 11. Topic naming and envelope design

**Topic naming** (one convention, enforced by IaC review):

```
<domain>.<event-or-entity>.v<major>          orders.v1, executions.v1, positions.v1
<domain>.commands.v<major>                    portfolio.commands.v1
<source-topic>.<consumer-group>.dlt           executions.v1.portfolio-service.dlt
<source-topic>-<consumer>-retry-<n>           orders.v1-notification-retry-0
```

Avoid environment names in topic names when clusters are per environment; avoid team names
(teams change, domains do not); version only on breaking changes.

**Envelope** ([`EventEnvelope.java`](snippets/src/main/java/com/acme/invest/common/events/EventEnvelope.java)):

| Field | Purpose |
|---|---|
| `eventId` (UUID) | unique id, generated once; consumer dedup key |
| `eventType` | logical type name (`ExecutionReported`), never a Java class name |
| `schemaVersion` | payload contract version |
| `occurredAt` | **business** time (when the fill happened), not publish time |
| `correlationId` | groups everything caused by one user intent (an order placement) |
| `causationId` | id of the message that directly caused this one (builds the causal tree) |
| `source` | producing service |
| `payload` | the domain event |

Payload vs headers: keep the envelope in the payload (survives sinks/replays/DLT tooling) and copy
the routing/tracing fields into headers (cheap to read without deserialization). W3C `traceparent`
goes in headers automatically via Micrometer/OpenTelemetry instrumentation.

Event naming: **past tense, business language** (`OrderPlaced`, `CashReserved`), not CRUD
(`OrderUpdated` with a diff says nothing about intent). Commands are imperative (`ReserveCash`) and
have exactly one handler.
