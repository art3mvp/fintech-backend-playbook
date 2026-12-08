# 03 - Kafka and event-driven architecture

## What you must be able to say

1. Kafka is a replicated, partitioned log: ordering is **per partition**, so the partition key
   (`accountId` at Acme Invest) is an architecture decision, and partitions cap consumer parallelism.
2. Durable financial events = `acks=all` + `min.insync.replicas=2` on RF 3 + idempotent producer,
   and a **transactional outbox** so the DB commit and the event can never diverge.
3. Delivery is at-least-once; I get "effectively once" with an **idempotent consumer** (dedup row in
   the same DB transaction). Kafka EOS only covers Kafka-to-Kafka, never my DB or an external call.
4. Errors are classified: transient -> bounded retries (blocking when order matters, retry topics
   when it does not), permanent and poison pills -> DLT with alerting and a replay path.
5. Multi-service money flows are **sagas** with persisted state, timeouts and compensations up to
   the pivot (venue execution), forward recovery after it; events are versioned contracts with
   schema compatibility enforced in CI.

---

## How this directory is organised

Read in this order; each file is self-contained and ends with its own pitfalls.

| File | Covers |
|---|---|
| [01-internals.md](01-internals.md) | brokers, partitions, offsets, segments, replication/ISR/acks, KRaft (ZooKeeper removed in 4.0), retention vs compaction, consumer groups, eager/cooperative/static/KIP-848 rebalancing, ordering and partition keys, hot keys, partition sizing, share groups |
| [02-producer.md](02-producer.md) | idempotent producer, retries and `delivery.timeout.ms`, batching/linger/compression, transactions and EOS, the durable config |
| [03-consumer-and-errors.md](03-consumer-and-errors.md) | poll loop, commit strategies, at-most/at-least/exactly-once, dedup table, lag/backpressure/concurrency/pause-resume, blocking vs non-blocking retries, DLT, poison pills, Spring Kafka error handling |
| [04-patterns.md](04-patterns.md) | dual write, outbox (polling and Debezium), inbox, saga (choreography vs orchestration, order -> reserve cash -> execute -> settle), notification vs ECST vs event sourcing, CQRS, claim check, compacted changelogs, request-reply, schema evolution, naming and envelope |
| [05-kafka-streams.md](05-kafka-streams.md) | KStream/KTable, aggregating fills into positions, windowing, Streams vs plain consumer vs Flink |
| [06-operations-aws.md](06-operations-aws.md) | key metrics, capacity, security (TLS/SASL/IAM/ACLs), multi-region/MirrorMaker 2, MSK vs Express vs Serverless vs self-managed, Kafka vs SQS/SNS/EventBridge/Kinesis |
| [07-testing-and-contracts.md](07-testing-and-contracts.md) | test pyramid, EmbeddedKafka vs Testcontainers, `TopologyTestDriver`, contract testing of events |

---

## The Acme Invest event landscape

```mermaid
flowchart LR
    subgraph order["order-service"]
        ODB[("orders + outbox_event<br/>+ place_order_saga")]
        REL["outbox relay /<br/>Debezium"]
        ODB --> REL
    end
    subgraph exec["execution-service"]
        EX["venue gateway"]
    end
    subgraph port["portfolio-service"]
        PP["PositionProjector<br/>(dedup + positions)"]
        PDB[("positions, cash,<br/>processed_event")]
        PP --> PDB
    end
    subgraph pricing["pricing-service"]
        PR["quotes / FX"]
    end
    NS["notification-service"]

    REL -->|"orders.v1 (key accountId)"| K[(Kafka)]
    REL -->|"portfolio.commands.v1 / execution.commands.v1"| K
    EX -->|"executions.v1 (key accountId)"| K
    PR -->|"prices.v1 (key isin)"| K
    K -->|"executions.v1"| PP
    K -->|"portfolio.commands.v1"| PP
    K -->|"execution.commands.v1"| EX
    K -->|"order-saga.replies.v1"| ODB
    K -->|"orders.v1 (retry topics + DLT)"| NS
    PP -->|"positions.v1 (compacted)"| K
```

Consumer groups and partitions (details in [01-internals.md](01-internals.md#2-brokers-topics-partitions-offsets-segments)):

```mermaid
flowchart LR
    subgraph T["executions.v1 - 6 partitions, key = accountId"]
        p0[P0] --- p1[P1] --- p2[P2] --- p3[P3] --- p4[P4] --- p5[P5]
    end
    subgraph G1["group portfolio-service - 3 consumers"]
        c1["c1: P0, P1"]
        c2["c2: P2, P3"]
        c3["c3: P4, P5"]
    end
    subgraph G2["group analytics - 1 consumer"]
        a1["a1: P0..P5"]
    end
    T --> G1
    T --> G2
```

Every group receives every record; inside a group each partition has exactly one owner at a time;
a 7th portfolio consumer would be idle.

---

## Key design decisions (and the one-line reason)

| Decision | Reason |
|---|---|
| Key `orders.v1` and `executions.v1` by `accountId` | portfolio-service must apply an account's fills and cash moves in order; retail accounts spread load well |
| Same partition count (24) for orders and executions | co-partitioning for joins/Streams; room to scale consumers without repartitioning |
| RF 3, `min.insync.replicas=2`, `acks=all`, idempotence on, unclean election off | an acked fill survives one broker/AZ loss; cluster keeps accepting writes during rolling restarts |
| Outbox in order-service (polling relay first, Debezium when volume grows) | no dual write; simple to operate at the start |
| Idempotent consumers with `processed_event` + business unique keys | at-least-once delivery is the reality; dedup is the only way to be correct with a DB |
| Blocking retries for ledgers, retry topics for notifications | ordering matters for money, not for e-mails |
| DLT per consumer group with alerting and replay tooling | the same event can be poison for one consumer only; ownership is explicit |
| Orchestrated saga for order placement, choreography for side reactions | visibility, timeouts and compensation logic in one place where money is involved |
| Event-carried state transfer + envelope (`eventId`, `correlationId`, `causationId`, `occurredAt`, `schemaVersion`) | consumers work without calling back; full traceability |
| Avro + Schema Registry with `FULL_TRANSITIVE` for money topics | independent deploys and safe replay of history |

---

## Snippets

All under [`snippets/`](snippets/) in a real Maven/Gradle source layout (several services are shown
in one tree for convenience; in reality each lives in its own repo and database, and the Flyway
files `V1`/`V3` belong to order-service while `V2` belongs to portfolio-service).

| Snippet | What it shows |
|---|---|
| [`application.yml`](snippets/src/main/resources/application.yml) | safe producer/consumer/listener/streams config, static membership, cooperative assignor, MSK IAM profile |
| [`KafkaTopicsConfig.java`](snippets/src/main/java/com/acme/invest/config/KafkaTopicsConfig.java) | topic definitions: RF, min ISR, retention vs compaction, DLT |
| [`EventEnvelope.java`](snippets/src/main/java/com/acme/invest/common/events/EventEnvelope.java), [`EventHeaders.java`](snippets/src/main/java/com/acme/invest/common/events/EventHeaders.java) | envelope design, correlation/causation |
| [`OrderEvent.java`](snippets/src/main/java/com/acme/invest/order/events/OrderEvent.java), [`ExecutionReported.java`](snippets/src/main/java/com/acme/invest/execution/events/ExecutionReported.java) | sealed event hierarchy, logical type ids, BigDecimal + Money |
| [`OrderEventPublisher.java`](snippets/src/main/java/com/acme/invest/order/OrderEventPublisher.java) | producer with key, headers, business timestamp, async result handling |
| [`OrderCommandService.java`](snippets/src/main/java/com/acme/invest/order/OrderCommandService.java) | one DB transaction: order + outbox event + first saga command |
| [`OutboxEvent.java`](snippets/src/main/java/com/acme/invest/order/outbox/OutboxEvent.java), [`OutboxWriter.java`](snippets/src/main/java/com/acme/invest/order/outbox/OutboxWriter.java), [`OutboxRelay.java`](snippets/src/main/java/com/acme/invest/order/outbox/OutboxRelay.java), [`OutboxRelayConfig.java`](snippets/src/main/java/com/acme/invest/order/outbox/OutboxRelayConfig.java), [`V1__order_outbox.sql`](snippets/src/main/resources/db/migration/V1__order_outbox.sql) | transactional outbox, single-active polling relay with advisory lock and `SKIP LOCKED` |
| [`debezium-outbox-connector.json`](snippets/connect/debezium-outbox-connector.json) | CDC alternative with the Outbox Event Router |
| [`PlaceOrderSaga.java`](snippets/src/main/java/com/acme/invest/order/saga/PlaceOrderSaga.java), [`SagaMessages.java`](snippets/src/main/java/com/acme/invest/order/saga/SagaMessages.java), [`PlaceOrderSagaState.java`](snippets/src/main/java/com/acme/invest/order/saga/PlaceOrderSagaState.java), [`SagaReplyListener.java`](snippets/src/main/java/com/acme/invest/order/saga/SagaReplyListener.java), [`V3__place_order_saga.sql`](snippets/src/main/resources/db/migration/V3__place_order_saga.sql) | orchestrated saga with pattern-matching state machine, compensation and pivot |
| [`ExecutionListener.java`](snippets/src/main/java/com/acme/invest/portfolio/messaging/ExecutionListener.java), [`PositionProjector.java`](snippets/src/main/java/com/acme/invest/portfolio/messaging/PositionProjector.java), [`V2__portfolio_inbox.sql`](snippets/src/main/resources/db/migration/V2__portfolio_inbox.sql) | idempotent consumer: manual ack + dedup table + business unique key |
| [`KafkaErrorHandlingConfig.java`](snippets/src/main/java/com/acme/invest/portfolio/config/KafkaErrorHandlingConfig.java), [`TypedListenerFactories.java`](snippets/src/main/java/com/acme/invest/config/TypedListenerFactories.java) | `DefaultErrorHandler` + exponential back-off + DLT per group, `ErrorHandlingDeserializer`, typed factories |
| [`OrderNotificationListener.java`](snippets/src/main/java/com/acme/invest/notification/OrderNotificationListener.java) | `@RetryableTopic` non-blocking retries + `@DltHandler` |
| [`PositionsTopology.java`](snippets/src/main/java/com/acme/invest/portfolio/streams/PositionsTopology.java) | Kafka Streams: fills -> positions KTable -> compacted topic; 1-minute windowed volume |
| [`ExecutionReported.v1.avsc`](snippets/src/main/avro/ExecutionReported.v1.avsc), [`ExecutionReported.v2.avsc`](snippets/src/main/avro/ExecutionReported.v2.avsc) | Avro schema and a FULL-compatible evolution |
| [`ExecutionListenerIT.java`](snippets/src/test/java/com/acme/invest/portfolio/ExecutionListenerIT.java) | Testcontainers (Kafka + PostgreSQL): duplicate delivery applied once, poison pill to DLT |

Dependencies assumed: Spring Boot 3.x starters (web, data-jpa, jdbc, flyway, kafka), `kafka-streams`,
`spring-boot-testcontainers`, Testcontainers `kafka` + `postgresql` modules, Awaitility,
`aws-msk-iam-auth` for the `aws` profile. Versions come from the Spring Boot BOM.

---

## Common mistakes / red flags

Red flags an interviewer listens for, and what to say instead:

- **"Kafka guarantees ordering."** Only per partition, and only while the partition count and key
  stay the same and the producer is idempotent.
- **"We use exactly-once, so no duplicates."** EOS is Kafka-to-Kafka. With a DB or HTTP side effect
  you need idempotent consumers.
- **`kafkaTemplate.send()` inside `@Transactional`** (dual write). Use an outbox.
- **`acks=1` or `min.insync.replicas=1` for money**, or unclean leader election enabled.
- **Auto-commit with asynchronous processing**, or committing offsets before the DB commit.
- **No `ErrorHandlingDeserializer`**: one bad message blocks a partition forever.
- **Infinite blocking retries**: a permanent error stalls every account on that partition.
- **Retry topics on ordered ledger data**: a SELL overtakes its BUY.
- **Thread pool inside the listener**: ordering and offset semantics silently broken.
- **New `eventId` on each retry** or no stable id at all: dedup impossible.
- **Adding partitions to a keyed topic in place** without a migration plan.
- **Too many partitions "for scale"** with small payloads: worse batching, slower failover, cost.
- **Request-reply over Kafka** for queries that need an immediate answer.
- **Breaking schema changes** (rename, type change, field without default) without a new topic version.
- **Java class names as type ids** in JSON events.
- **No DLT alerting / no replay tool**: the DLT becomes a silent data-loss bin.
- **Saga without timeouts or without a pivot analysis**: "compensating" a market execution.
- **`auto.offset.reset=latest`** for a new consumer of business events.
- **Testing with mocks only**: serialization, offsets and SQL never exercised.

---

## Interview questions

**1. How does Kafka guarantee ordering, and how did you choose the partition key?**
Ordering exists only within a partition. The default partitioner hashes the key, so the same key
always goes to the same partition while the partition count is unchanged. I choose the key from
"which consumer needs which events in order": portfolio-service updates cash and positions per
account, so `accountId`. `orderId` would order an order's lifecycle but let a SELL fill overtake
the BUY of another order on the same account.

**2. What does `acks=all` actually wait for, and why also `min.insync.replicas=2`?**
For all replicas currently in the ISR. If followers drop out, the ISR can shrink to the leader alone
and `acks=all` becomes `acks=1`. `min.insync.replicas=2` rejects writes in that case, so an
acknowledged record always exists on at least two brokers. With RF 3 the cluster still accepts writes
with one broker down.

**3. What does the idempotent producer solve and what not?**
It removes duplicates and reordering caused by producer retries within one producer session (PID +
per-partition sequence numbers). It does not deduplicate an application that sends the same event
twice, or a restarted producer; consumers still dedup on `eventId`.

**4. Explain exactly-once in Kafka. Does it make our position updates exactly-once?**
EOS = idempotent producer + transactions (atomic writes to several partitions plus the consumer
offset commit) + `read_committed` consumers. It is exactly-once for consume-process-produce within
Kafka. Our positions are in PostgreSQL, which is not in the Kafka transaction, so no: we use
at-least-once plus a dedup row in the same DB transaction as the update.

**5. What is the dual-write problem and how does the outbox solve it?**
Writing to the DB and publishing to Kafka are two independent operations; a crash between them
leaves one without the other. The outbox writes the event into a table in the same local transaction
as the business change; a relay (polling or CDC) publishes it afterwards, at-least-once. Consumers
dedup.

**6. Polling relay or Debezium?**
Polling: no extra infrastructure, latency of the poll interval, DB load, needs a single active relay
for ordering. Debezium: near-real-time from the WAL, commit order, no updates on the outbox, but a
Kafka Connect cluster and replication slots to monitor (a stopped connector retains WAL). I start
with polling and move to CDC when volume or the number of services justifies a platform component.

**7. How do you build an idempotent consumer?**
Stable `eventId` from the producer; in one DB transaction insert `(consumer, eventId)` into a
`processed_event` table with `ON CONFLICT DO NOTHING` and apply the effect only if the insert
happened; acknowledge the offset after commit. Add a natural business unique key (venue
`executionId`) as a second net. Keep dedup rows longer than any possible redelivery.

**8. Blocking vs non-blocking retries?**
Blocking (`DefaultErrorHandler`) seeks back and retries in place: preserves order, stalls the
partition. Non-blocking (`@RetryableTopic`) republishes to delayed retry topics: main flow continues,
ordering per key is lost. Ledgers: blocking with a bounded back-off then DLT. Notifications: retry
topics.

**9. What is a poison pill and how do you handle it in Spring Kafka?**
A record that can never be processed, typically undeserializable. Without protection the
deserializer fails inside `poll()` and the consumer loops forever on that offset. Wrap the
deserializer in `ErrorHandlingDeserializer`; the error handler gets a non-retryable
`DeserializationException` and the `DeadLetterPublishingRecoverer` publishes the raw bytes plus
diagnostic headers to the DLT.

**10. What happens when processing takes longer than `max.poll.interval.ms`?**
The consumer is considered stuck and leaves the group; its partitions are reassigned and the
uncommitted records are processed again elsewhere; its later commit fails. Fix the slow processing,
reduce `max.poll.records`, and only then consider raising the interval. Use pause/resume when a
downstream is unavailable.

**11. Eager vs cooperative rebalancing, static membership and KIP-848?**
Eager: everyone revokes everything, stop-the-world. Cooperative: only moved partitions are revoked.
Static membership: stable `group.instance.id`, restarts within the session timeout do not rebalance.
KIP-848 (GA in Kafka 4.0, opt-in with `group.protocol=consumer`): the broker computes assignments and
members reconcile incrementally without a global barrier, so rebalances are cheaper and a slow member
cannot block the group.

**12. How many partitions would you create for `executions.v1`?**
Max of: peak consumer parallelism I need, target throughput divided by measured per-partition
throughput (usually limited by the consumer's DB writes), plus growth headroom because adding
partitions later remaps keys. Something like 24 for a retail broker, with a number divisible by
likely instance counts; not hundreds, which cost batching efficiency and failover time.

**13. Choreography or orchestration for order placement?**
Orchestration: the flow has compensations, timeouts, partial fills and audit needs; a persisted saga
state answers "where is order X" and keeps the logic in one place. Commands go out through the
outbox in the same transaction as the state change. Side reactions such as notifications stay
choreographed.

**14. What is the pivot in the order saga and why does it matter?**
Execution at the venue. Before it, failures are compensated (release reserved cash). After it, the
trade exists in the market; undoing it would expose the client to market risk, so later steps
(settlement) must be retried until they succeed (forward recovery) with an operations path for
exceptions.

**15. Event notification vs event-carried state transfer vs event sourcing?**
Notification: tiny event, consumers call back for data, coupling at runtime. ECST: the event carries
the state consumers need, so they work independently, at the cost of bigger contracts and duplicated
data. Event sourcing: events are the system of record, state is derived; great audit and temporal
queries, more complexity (snapshots, upcasting, GDPR).

**16. How do you evolve an event schema without breaking consumers?**
Schema Registry with a compatibility mode (FULL_TRANSITIVE for money topics), checked in CI, auto
registration off in production. Add optional fields with defaults; never rename or change types in
place; give enums a default. For a truly breaking change, create `executions.v2`, dual-publish,
migrate consumers, retire v1. Semantic changes need a new field or event type even when the schema
check passes.

**17. When would you not use Kafka?**
For a simple work queue with per-message retries and no replay need (SQS), fan-out to heterogeneous
targets and SaaS integrations (SNS/EventBridge), or synchronous queries (HTTP/gRPC). Also when the
team cannot operate it and a managed queue covers the needs.

**18. Kafka Streams or a plain consumer for positions?**
A plain idempotent consumer writing to PostgreSQL for the system of record (queried by APIs, joined
with cash, audited). Kafka Streams for derived Kafka-to-Kafka views such as a positions feed or
windowed volume, where its EOS and state stores shine.

**19. Which metrics would you alert on?**
Consumer time lag and its growth, DLT writes, outbox oldest-unpublished age, under-replicated and
under-min-ISR partitions, offline partitions, request latency p99, rebalance rate, producer error rate.

**20. How do you test it?**
Logic unit-tested without Kafka; Streams with `TopologyTestDriver`; integration tests with
Testcontainers (real Kafka and PostgreSQL) for duplicates, poison pills, retries and DLT; schema
compatibility and consumer contracts in CI.

---

## Explain it in 60 seconds

"At Acme Invest, Kafka is the backbone between order, execution, portfolio and notification services.
I treat it as a replicated log: ordering is per partition, so orders and executions are keyed by
account, which is the scope where cash and positions must be consistent. Topics have replication 3
with min in-sync replicas 2 and producers use acks all with idempotence, so an acknowledged fill
survives losing a broker. Services never publish directly after a database commit; they write to a
transactional outbox in the same transaction, and a relay or Debezium publishes it. Delivery is
at-least-once, so every consumer is idempotent: the dedup row and the business update commit
together, and only then is the offset committed. Transient errors get bounded retries, blocking where
order matters; poison messages go to a per-consumer dead-letter topic with alerting and replay.
Placing an order is an orchestrated saga: reserve cash, execute, settle, with timeouts and
compensation up to the execution, and forward recovery after it. Events have a standard envelope with
correlation and causation ids, and Avro schemas whose compatibility is enforced in CI."

---

## Version notes (verified at the time of writing; re-check before quoting)

- Kafka 4.0 (March 2025): ZooKeeper removed, KRaft only; KIP-848 consumer protocol GA, opt-in on
  clients with `group.protocol=consumer`; share groups early access; Java 17 for brokers, Java 11 for
  clients/Streams.
- Kafka 4.2: share groups (Queues for Kafka) described as production-ready; Streams rebalance
  protocol (KIP-1071) GA with a limited feature set.
- Producer defaults in current docs: `acks=all`, `enable.idempotence=true`, `linger.ms=5`,
  `batch.size=16384`, `delivery.timeout.ms=120000`, `max.in.flight.requests.per.connection=5`.
- Consumer defaults in current docs: `max.poll.interval.ms=300000`, `max.poll.records=500`,
  `session.timeout.ms=45000`, `heartbeat.interval.ms=3000`, `group.protocol=classic`,
  `isolation.level=read_uncommitted`, `auto.offset.reset=latest`.
- MSK Express brokers: 3 AZ only, KRaft from 3.9, supported versions listed as 3.6, 3.8, 3.9 and 4.2
  at the time of checking, incomplete Kafka Streams support and no KIP-932 yet. MSK Serverless: IAM
  access control required, Kafka ACLs not supported.
- Spring Kafka: `DefaultErrorHandler` default back-off `FixedBackOff(0, 9)`; default fatal exception
  list as quoted in [03](03-consumer-and-errors.md); async listener return types and exception-based
  DLT routing since 3.2.
