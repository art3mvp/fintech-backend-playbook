# 03 - Consumers, delivery semantics and error handling

[Back to README](README.md) | Code:
[`ExecutionListener.java`](snippets/src/main/java/com/acme/invest/portfolio/messaging/ExecutionListener.java),
[`PositionProjector.java`](snippets/src/main/java/com/acme/invest/portfolio/messaging/PositionProjector.java),
[`KafkaErrorHandlingConfig.java`](snippets/src/main/java/com/acme/invest/portfolio/config/KafkaErrorHandlingConfig.java),
[`OrderNotificationListener.java`](snippets/src/main/java/com/acme/invest/notification/OrderNotificationListener.java),
[`V2__portfolio_inbox.sql`](snippets/src/main/resources/db/migration/V2__portfolio_inbox.sql)

---

## 1. The poll loop

Under every `@KafkaListener` there is this loop, run by one thread per consumer:

```java
while (running) {
    ConsumerRecords<K, V> records = consumer.poll(Duration.ofMillis(...)); // fetch + group liveness
    for (var record : records) {
        process(record);                                                    // your code
    }
    consumer.commitSync(offsetsOfProcessedRecords);                         // or async / auto
}
```

Facts to know:
- `KafkaConsumer` is **not thread-safe**. One consumer per thread; Spring's `concurrency=3` means
  3 consumers (3 threads) in the same group inside one instance.
- `poll()` returns up to `max.poll.records` (default 500). The time to process them all must stay
  below `max.poll.interval.ms` (default 5 min) or the consumer is evicted from the group.
- The committed offset is **the next offset to read** (last processed + 1). Spring handles that.
- Commits are per partition. Committing offset 100 on partition 3 says nothing about partition 4.

---

## 2. Offset commit strategies

| Strategy | How | Risk |
|---|---|---|
| Auto-commit (`enable.auto.commit=true`) | client commits the offsets returned by the previous `poll()` every `auto.commit.interval.ms` | commits records you have **not finished** processing if you hand them to another thread; on a crash, partially processed work can be lost or redone |
| Commit after each record (`AckMode.RECORD`) | container commits after the listener returns | safest ordering; more commit traffic |
| Commit after the batch (`AckMode.BATCH`, Spring default) | container commits after all records from the poll were processed | crash mid-batch redelivers the whole batch (fine with idempotent consumers) |
| Manual (`AckMode.MANUAL` / `MANUAL_IMMEDIATE`) | your code calls `ack.acknowledge()` | you decide *after* your DB transaction committed; forgetting to ack stalls commits |

Spring Kafka disables Kafka's auto-commit by default and lets the container commit. Acme Invest
uses `MANUAL` in portfolio-service so the offset is committed only after the DB transaction:
`MANUAL` queues the ack and the container commits after the listener returns;
`MANUAL_IMMEDIATE` commits synchronously inside `acknowledge()`, which is fine **only if you call it
after** the DB commit (never from inside the `@Transactional` method).

**The ordering of "commit DB" and "commit offset" defines your semantics:**

```mermaid
flowchart LR
    A["poll() record"] --> B{"which first?"}
    B -->|"commit offset, then process"| C["crash after commit = record lost<br/>AT-MOST-ONCE"]
    B -->|"process + DB commit, then commit offset"| D["crash between = record redelivered<br/>AT-LEAST-ONCE"]
    D --> E["+ dedup table in the same DB tx<br/>= EFFECTIVELY ONCE"]
```

---

## 3. At-most-once, at-least-once, exactly-once: what is really guaranteed

- **At-most-once**: commit before processing. Never duplicates, may lose. Acceptable for
  telemetry, never for fills or cash.
- **At-least-once**: commit after processing. Never loses (given durable producers), may
  duplicate. The normal Kafka mode.
- **Exactly-once (Kafka EOS)**: Kafka transactions make *"read from Kafka, write to Kafka, commit
  the input offset"* atomic. Kafka Streams with `exactly_once_v2` is the main user.

**What EOS does not cover** (the senior part of the answer):
- **Side effects outside Kafka**: writing to PostgreSQL/DynamoDB, calling the exchange or a payment
  API, sending e-mail. These are not part of the Kafka transaction. If processing is retried, they
  happen again.
- **Duplicates created upstream**: if the producing service publishes the same business event
  twice with two different transactions, EOS faithfully delivers both.
- **Non-transactional readers**: `read_uncommitted` consumers see aborted records.

So for a service whose output is a database (portfolio-service), the answer is:
**at-least-once delivery + idempotent processing** ("effectively once"). The dedup record and the
business update are committed in **one local DB transaction**, which is the only atomicity that
actually spans "processed" and "effect applied".

For an **external call** (e.g. execution-service sending an order to a venue), you cannot put the
venue in your transaction. Make the call idempotent on the other side (client order id = `orderId`,
venues reject duplicate client order ids), or record intent first and reconcile (see saga timeouts
and reconciliation in [04-patterns.md](04-patterns.md)).

---

## 4. The idempotent consumer with a dedup table

Code: [`PositionProjector.applyOnce`](snippets/src/main/java/com/acme/invest/portfolio/messaging/PositionProjector.java)

```sql
-- same transaction as the position update
INSERT INTO processed_event (consumer_name, event_id, topic, kafka_partition, kafka_offset)
VALUES (:consumer, :eventId, :topic, :partition, :offset)
ON CONFLICT (consumer_name, event_id) DO NOTHING;     -- 0 rows -> duplicate -> skip
```

Design points:
- **Dedup key = `eventId`** generated once by the producer (and kept in the outbox row, so relay
  re-sends carry the same id). Plus a **natural business key** where one exists (`executionId`
  unique in `position_ledger`) as a second net against upstream bugs that re-emit with a new id.
- **Same transaction** as the effect. If they were separate, a crash between them recreates the
  problem.
- **Consumer-scoped** (`consumer_name` in the PK): the same event can be processed by several
  consumers of the same service.
- **Retention of the dedup table** must be longer than any possible redelivery: topic retention
  + operational replays. Purge by age with an index on `processed_at`.
- **Alternative without a table**: make the update itself idempotent (`UPSERT position SET
  quantity = :absoluteValue` from a state event, or apply only if `event.version > row.version`).
  Works for state-carrying events, not for deltas like fills.
- **DynamoDB variant**: conditional `PutItem` with `attribute_not_exists(eventId)` inside a
  `TransactWriteItems` together with the position update.

---

## 5. Lag, `max.poll.interval.ms`, backpressure and concurrency

**Consumer lag** = log end offset - committed offset, per partition. It is the single most
important consumer health signal. Alert on lag **growing over time** (and on time-based lag, "how
old is the oldest unprocessed record"), not on an absolute number.

**Kafka has built-in backpressure**: consumers *pull*. A slow consumer does not overload anything,
it just lags. The danger is a consumer that is slow **per poll**: N records x slow DB call >
`max.poll.interval.ms` -> eviction -> rebalance -> the same records are reprocessed by another
member, which is also slow -> rebalance storm.

Fixes, in order of preference:
1. Make processing faster (batch DB writes, indexes, fewer remote calls).
2. Lower `max.poll.records` so each poll is bounded.
3. Raise `max.poll.interval.ms` (hides the symptom; also delays detection of a stuck consumer).
4. Use **pause/resume**: `consumer.pause(partitions)` keeps polling (heartbeats, liveness) without
   fetching, e.g. while a downstream circuit breaker is open. Spring exposes it via
   `KafkaListenerEndpointRegistry.getListenerContainer(id).pause()` / `resume()` and per-partition
   `pausePartition()`. Non-blocking retry topics also use pausing internally.

**Concurrency options**

| Option | Ordering | Notes |
|---|---|---|
| More partitions + more consumers (`concurrency`, more pods) | preserved per partition | the default answer; bounded by partition count |
| Process a batch in parallel per key inside one consumer | preserved per key if you group by key | e.g. Confluent's parallel consumer library; more complex offset tracking |
| Hand records to a thread pool | **lost** | also breaks offset semantics (you may commit before a worker finishes) |

Virtual threads (Java 21) help when the listener blocks on I/O, but they do not change the rule:
**ordering is per partition, and parallelism inside a partition breaks it** unless you partition
work by key yourself.

---

## 6. Error handling: classify first

| Failure type | Example | Correct reaction |
|---|---|---|
| **Transient** | DB failover, timeout to pricing-service, optimistic lock conflict | retry with back-off |
| **Permanent data error** | invalid ISIN, SELL bigger than position, schema mismatch | do not retry; dead-letter + alert |
| **Poison pill** | bytes that cannot be deserialized | must never reach your listener; route to DLT |
| **Bug** | NPE in new code | stop or DLT, fix, replay from DLT |

### 6.1 Blocking retries (`DefaultErrorHandler`)

The container catches the exception, **seeks the partition back** to the failed record and
redelivers it after a back-off. After the retries are exhausted, a **recoverer** (e.g.
`DeadLetterPublishingRecoverer`) handles the record and processing moves on.

- Default: `FixedBackOff(0, 9)` = 10 attempts, no delay. Configure it explicitly.
- Non-retryable exceptions skip the retries: by default `DeserializationException`,
  `MessageConversionException`, `ConversionException`, `MethodArgumentResolutionException`,
  `NoSuchMethodException`, `ClassCastException`; add your own with `addNotRetryableExceptions`.
- **Preserves order** (the partition waits), at the cost of **stalling the partition** during the
  back-off. Keep total back-off far below `max.poll.interval.ms`.
- Right choice for portfolio-service: fills of one account must be applied in order.

### 6.2 Non-blocking retries (retry topics, `@RetryableTopic`)

The failed record is **republished** to `topic-retry-0` (then `-1`, ...) with a due timestamp and
the original offset is committed; a separate consumer processes the retry topic when the delay has
passed (pausing the partition until then). After the last attempt it goes to the DLT.

- Main topic keeps flowing: one slow dependency does not block unrelated accounts.
- **Breaks ordering**: later records of the same key overtake the retried one.
- Extra topics per consumer group; the record is copied (and its offset changes).
- Right choice for notification-service: an e-mail provider outage should not delay every other
  notification, and notifications are independent.

```mermaid
flowchart LR
    M["orders.v1"] -->|"fail"| R0["orders.v1-notification-retry-0<br/>(10 s)"]
    R0 -->|"fail"| R1["...-retry-1 (30 s)"]
    R1 -->|"fail"| R2["...-retry-2 (90 s)"]
    R2 -->|"fail"| D["orders.v1-notification-dlt"]
    M -->|"ok"| OK["done"]
    R0 -->|"ok"| OK
    R1 -->|"ok"| OK
    R2 -->|"ok"| OK
```

### 6.3 Poison pills and deserialization errors

Without protection, a record that fails **deserialization** throws inside `poll()`, before your
listener is called; the consumer cannot skip it and loops on the same offset forever, blocking the
partition. Fix: wrap the real deserializer in **`ErrorHandlingDeserializer`**. It catches the
exception, returns `null` and puts the failure (and the raw bytes) in a header; the error handler
sees a `DeserializationException`, which is non-retryable, and the recoverer publishes the original
bytes to the DLT.

DLT publishing detail: deserialization failures carry the **raw `byte[]`**, listener failures carry
the **deserialized object**. Configure the `DeadLetterPublishingRecoverer` with a map of templates
(`byte[]` -> `ByteArraySerializer`, `Object` -> `JsonSerializer`), as in
[`KafkaErrorHandlingConfig.java`](snippets/src/main/java/com/acme/invest/portfolio/config/KafkaErrorHandlingConfig.java).

### 6.4 Dead-letter topics: design and operations

- **Name and ownership**: one DLT per consumer group and source topic
  (`executions.v1.portfolio-service.dlt`): the same event can be poison for one consumer and fine for
  another, and the owning team is obvious.
- **Same partition count** as the source if the recoverer keeps the partition (default), so the
  DLT preserves per-key order for replay.
- **Headers**: the recoverer adds `kafka_dlt-original-topic/partition/offset/timestamp`,
  `kafka_dlt-exception-fqcn/message/stacktrace`, `kafka_dlt-original-consumer-group`.
- **Retention**: long (weeks); a DLT entry is an open incident.
- **Alert** on any DLT write for money topics; dashboards per DLT.
- **Replay**: a tool or job that reads DLT entries (after the fix is deployed) and republishes them
  to the original topic (or calls the processor directly). Replays rely on idempotent consumers.
- **Ordering caveat**: once a record of account A is in the DLT, later records of account A were
  processed without it. For fills that may mean a position temporarily wrong. Options: stop the
  partition instead of dead-lettering (some teams prefer "stop the line" for ledgers), or park all
  subsequent records of the same key ("parking lot" per key) until the first one is resolved.
  Choose explicitly and say why.

---

## 7. Spring Kafka in one table

| Need | Spring Kafka feature |
|---|---|
| Typed listener per topic | `@KafkaListener(containerFactory = ...)` + a factory per value type ([`TypedListenerFactories`](snippets/src/main/java/com/acme/invest/config/TypedListenerFactories.java)) |
| Commit after DB tx | `ack-mode: manual` + `Acknowledgment.acknowledge()` |
| Blocking retry + DLT | `DefaultErrorHandler(new DeadLetterPublishingRecoverer(...), backOff)` |
| Non-blocking retry + DLT | `@RetryableTopic` + `@DltHandler` |
| Poison pill protection | `ErrorHandlingDeserializer` wrapping `JsonDeserializer`/`KafkaAvroDeserializer` |
| Pause/resume | `KafkaListenerEndpointRegistry` -> container `pause()`, `pausePartition()` |
| Tracing | `spring.kafka.template.observation-enabled`, `spring.kafka.listener.observation-enabled` |
| Async listener return | `CompletableFuture` return types (spring-kafka 3.2+) |
| Exception-based DLT routing | `@RetryableTopic(exceptionBasedDltRouting = ...)` (3.2+) |

---

## 8. Common consumer mistakes

- Auto-commit + async processing: offsets committed for work that never finished.
- `@Transactional` on the listener with `MANUAL_IMMEDIATE` ack inside it: offset committed before
  the DB commit.
- Retrying forever with blocking retries: one bad record stops a partition (and every account on it).
- No `ErrorHandlingDeserializer`: one malformed record blocks a partition.
- Thread pools inside the listener: ordering and offset semantics silently broken.
- Treating "exactly-once" as a Kafka setting rather than a property of the whole pipeline.
- `auto.offset.reset=latest` on a new group for business events: the first deployment silently
  skips everything that was published before it started.
