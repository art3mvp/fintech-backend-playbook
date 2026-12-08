# 02 - The producer: durability, ordering, throughput, transactions

[Back to README](README.md) | Code: [`application.yml`](snippets/src/main/resources/application.yml),
[`OrderEventPublisher.java`](snippets/src/main/java/com/acme/invest/order/OrderEventPublisher.java)

---

## 1. What `send()` really does

`KafkaTemplate.send()` / `KafkaProducer.send()` is **asynchronous**:

1. Serialize key and value; pick the partition (explicit, or `hash(key) % n`, or sticky if no key).
2. Append to an in-memory **batch** for that partition (the *record accumulator*, bounded by
   `buffer.memory`; if full, `send()` blocks up to `max.block.ms`).
3. A background **sender thread** ships ready batches to partition leaders.
4. The returned `CompletableFuture` completes when the broker acknowledges (per `acks`) or the
   delivery finally fails.

Two consequences people miss:
- A `send()` that returned without exception has **not** been persisted yet. If you need to know,
  look at the future (callback or `.get()` with a timeout).
- On shutdown, unsent batches in memory are lost unless the producer is flushed/closed gracefully
  (Spring does this on context close; `kill -9` does not).

---

## 2. The idempotent producer

**Problem**: the producer sends a batch, the broker writes it, the ack is lost (timeout, leader
change). The producer retries and the broker writes it **again**: duplicate. Or with several
in-flight batches, batch 2 succeeds while batch 1 is retried: **reordered**.

**Solution** (`enable.idempotence=true`): the broker assigns the producer a **producer id (PID)**
and the producer numbers each batch per partition with a **sequence number**. The leader keeps the
last sequence numbers per PID/partition and:
- drops a batch it has already written (duplicate) but still acks it;
- rejects an out-of-order sequence so the client can retry in order.

Requirements (enforced by the client): `acks=all`, `retries > 0`,
`max.in.flight.requests.per.connection <= 5`. Since Kafka 3.0 idempotence is **on by default**
unless a conflicting setting disables it. Set it explicitly anyway: a teammate adding `acks=1`
silently turns it off (or gets a `ConfigException` if idempotence is explicitly `true`, which is
exactly what you want).

**Scope**: idempotence covers **retries inside one producer session**. It does *not* deduplicate:
- your application calling `send()` twice for the same business event (e.g. outbox relay crashed
  after sending but before marking the row as published);
- a restarted producer (new PID) re-sending.

That is why consumers still need **idempotency based on `eventId`**. The idempotent producer
removes *infrastructure* duplicates; the dedup table removes *application* duplicates.

---

## 3. Retries and timeouts: think in `delivery.timeout.ms`

Modern clients retry essentially forever (`retries` defaults to `Integer.MAX_VALUE`); the real
bound is **`delivery.timeout.ms`** (default 120 s): the total time from `send()` until the record
is acknowledged or failed, including time waiting in the batch, in flight and in retries.

```
delivery.timeout.ms >= linger.ms + request.timeout.ms
```

| Setting | Default (Kafka 4.x docs) | Why you touch it |
|---|---|---|
| `acks` | `all` | never lower it for business events |
| `enable.idempotence` | `true` | keep it on, set it explicitly |
| `max.in.flight.requests.per.connection` | 5 | <= 5 required for idempotent ordering |
| `delivery.timeout.ms` | 120 000 | how long the business can wait before treating a publish as failed |
| `request.timeout.ms` | 30 000 | per request; a retry happens after this |
| `retries` | 2 147 483 647 | leave it; bound with `delivery.timeout.ms` |
| `linger.ms` | 5 (was 0 before Kafka 4.0) | latency vs batch size |
| `batch.size` | 16 384 bytes | upper bound per partition batch |
| `compression.type` | `none` | `zstd`/`lz4` for JSON |

What happens when delivery finally fails? The future completes exceptionally. With the
**outbox** pattern this is harmless: the row stays unpublished and the relay tries again later.
Without an outbox, you now have a DB change with no event (see the dual-write problem in
[04-patterns.md](04-patterns.md)).

---

## 4. Batching, linger, compression

- **Batching**: one request carries many records per partition. Larger batches = fewer requests,
  better compression, higher throughput, slightly higher latency.
- **`linger.ms`**: how long the producer waits for more records before sending a non-full batch.
  Kafka 4.0 changed the default from 0 to 5 ms (KIP-1030) because a few milliseconds buy much
  better batching. For order events, 5-10 ms is invisible to a user; for a high-volume
  `prices.v1` producer, 10-50 ms can cut broker load dramatically.
- **Compression** is applied per batch, so it benefits from batching. JSON compresses very well.
  `zstd` gives the best ratio, `lz4` the lowest CPU cost. Brokers store the batch compressed
  (as long as the topic's `compression.type` is `producer`), consumers decompress.
- **Keys and batching**: with a key, batches form per partition; with many partitions and low
  volume per partition, batches stay small. Another reason not to over-partition.

---

## 5. Transactions (and what they are for)

Kafka transactions let a producer write to **several partitions/topics and commit consumer
offsets** atomically: either all of it becomes visible to `read_committed` consumers or none.

How it works (short version):
1. Producer configured with a stable `transactional.id` (Spring: `transaction-id-prefix`).
   `initTransactions()` registers it with a **transaction coordinator** and bumps an **epoch**:
   any older producer instance with the same id is **fenced** (zombie fencing).
2. `beginTransaction()`, `send(...)` to any partitions, `sendOffsetsToTransaction(offsets, groupMetadata)`.
3. `commitTransaction()`: the coordinator writes a commit marker into every touched partition
   (two-phase commit within Kafka).
4. Consumers with `isolation.level=read_committed` only see records of committed transactions,
   and only up to the **last stable offset** (LSO): an open transaction delays visibility of
   everything after it on that partition.

**Exactly-once semantics (EOS) = idempotent producer + transactions + read_committed**, and it
holds for **consume -> process -> produce inside Kafka** (Kafka Streams with
`processing.guarantee=exactly_once_v2` does all of this for you).

What it does **not** give you:
- Exactly-once side effects outside Kafka. A DB write, an HTTP call to the exchange, an e-mail:
  none of them takes part in the Kafka transaction. If the transaction aborts after the DB commit,
  the record is reprocessed and the DB write happens twice unless the consumer is idempotent.
- Atomicity between your **database** and Kafka. There is no XA/2PC with Kafka in practice
  (Spring's `ChainedKafkaTransactionManager` was deprecated precisely because it is "best effort":
  two commits in sequence, a crash between them breaks atomicity). Use the **outbox**.

Costs: extra round trips (coordinator, markers), lower throughput for small transactions,
`read_committed` consumers see data later (LSO), and stuck transactions can block consumers until
`transaction.timeout.ms`. Use transactions when you actually do consume-transform-produce in Kafka;
do not turn them on "for safety" in a service whose output is a database.

---

## 6. The durable configuration for financial events

Producer (see [`application.yml`](snippets/src/main/resources/application.yml)):

```yaml
spring.kafka.producer:
  acks: all
  compression-type: zstd
  batch-size: 65536
  properties:
    enable.idempotence: true
    max.in.flight.requests.per.connection: 5
    delivery.timeout.ms: 120000
    request.timeout.ms: 30000
    linger.ms: 10
```

Topic: `replication.factor=3`, `min.insync.replicas=2`, `unclean.leader.election.enable=false`,
replicas spread across 3 AZs, retention long enough to rebuild consumers (days to weeks for
events; compacted for state).

Application: events written via the **transactional outbox**, stable `eventId` generated once,
key chosen for ordering (`accountId`), metadata headers, schema-validated payload.

Say it as one sentence: *"acks=all with min ISR 2 on RF 3 so an acked write survives a broker
loss, idempotence so retries cannot duplicate or reorder, a delivery timeout that matches the
business, and an outbox so a DB commit and its event can never diverge."*

---

## 7. Keys, headers and timestamps in practice

From [`OrderEventPublisher.java`](snippets/src/main/java/com/acme/invest/order/OrderEventPublisher.java):

```java
String key = event.payload().accountId().toString();      // ordering scope
var headers = new RecordHeaders();
headers.add(EventHeaders.EVENT_ID, bytes(event.eventId()));
headers.add(EventHeaders.EVENT_TYPE, bytes(event.eventType()));
headers.add(EventHeaders.CORRELATION_ID, bytes(event.correlationId()));
var record = new ProducerRecord<String, Object>(TOPIC, null,
        event.occurredAt().toEpochMilli(), key, event, headers); // business time as record timestamp
return kafkaTemplate.send(record);
```

- **Key**: always explicit for business events. A `null` key is a decision ("no ordering needed").
- **Headers**: metadata for infrastructure (routing, tracing, DLT tooling) without deserializing
  the payload. Keep the authoritative copy inside the envelope too (headers get lost in some sinks).
- **Timestamp**: `CreateTime` (default) is set by the producer; setting it to the business time
  makes Kafka Streams windows and time-based offset lookups (`offsetsForTimes`) meaningful. A topic
  can be configured with `LogAppendTime` instead if you prefer broker time.

---

## 8. Common producer mistakes

- `kafkaTemplate.send(...)` inside a `@Transactional` DB method: the event goes out even if the DB
  transaction later rolls back, or the DB commits and the send fails. Dual write. Use the outbox.
- Calling `.get()` on every send in a loop: serializes the producer to one in-flight record,
  throughput collapses. Send all, then wait on the futures (as the outbox relay does).
- Ignoring the future: failures are only logged by Spring at best; the business never knows.
- Generating a new `eventId` on retry: makes consumer dedup impossible.
- Using the Java class name as the type header (`__TypeId__`, Spring's JSON default): couples
  consumers to the producer's package structure. Disable it (`spring.json.add.type.headers=false`)
  and make the event type part of the contract.
- Lowering `acks` "for performance" instead of tuning batching/compression.
