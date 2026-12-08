# 05 - Kafka Streams basics (and when not to use it)

[Back to README](README.md) | Code:
[`PositionsTopology.java`](snippets/src/main/java/com/acme/invest/portfolio/streams/PositionsTopology.java)

---

## 1. What Kafka Streams is

A **Java library** (not a cluster) for stateful stream processing. Your app is a normal Spring
Boot service; scaling = more instances; Kafka itself coordinates the work (instances form a consumer
group, partitions are split into **tasks**). State lives in local **state stores** (RocksDB by
default) backed by **changelog topics** in Kafka, so state survives restarts and moves with tasks.

## 2. Core abstractions

| Abstraction | Semantics | Acme Invest example |
|---|---|---|
| `KStream<K,V>` | unbounded stream of **independent facts** (inserts) | every fill on `executions.v1` |
| `KTable<K,V>` | **changelog**: latest value per key (updates/upserts, null = delete) | position per `accountId\|isin` |
| `GlobalKTable<K,V>` | full copy of a table on **every** instance (no co-partitioning needed for joins) | instrument master data, FX rates |

Stream-table duality: a table is the aggregation of a stream; a table's changes form a stream
(`table.toStream()`).

Key operations:
- Stateless: `filter`, `map`, `mapValues`, `flatMap`, `branch/split`, `selectKey`.
- Stateful: `groupByKey().aggregate/count/reduce`, `join` (stream-stream within a window,
  stream-table, table-table), `windowedBy(...)`.
- **Repartitioning**: changing the key (`selectKey`, `groupBy`) before a stateful operation forces
  a write to an internal repartition topic so records with the same new key meet in the same task.
  Expensive (extra topic, extra hop); avoid unnecessary re-keys and use `mapValues` when the key
  stays the same.
- **Co-partitioning**: joining two streams/tables requires the same key and partition count on both
  sides. That is why `orders.v1` and `executions.v1` share key and partition count.

## 3. The positions topology

```mermaid
flowchart LR
    E["executions.v1<br/>key=accountId"] --> SK["selectKey<br/>accountId|isin"]
    SK --> RP["repartition topic<br/>fills-by-position"]
    RP --> AG["aggregate<br/>PositionState.apply(fill)"]
    AG <--> ST[("positions-store<br/>RocksDB + changelog")]
    AG --> T["KTable -> toStream<br/>qty 0 -> tombstone"]
    T --> P["positions.v1<br/>compacted"]
    E --> GB["groupBy isin"] --> W["1-min tumbling windows<br/>grace 30 s"] --> S["suppress until<br/>window closes"] --> V["instrument-volume-1m.v1"]
```

Excerpt:

```java
KTable<String, PositionState> positions = fills
        .selectKey((accountId, env) -> accountId + "|" + env.payload().isin())
        .groupByKey(Grouped.with("fills-by-position", Serdes.String(), fillSerde))
        .aggregate(PositionState::empty,
                (key, env, current) -> current.apply(env.payload()),
                Materialized.<String, PositionState, KeyValueStore<Bytes, byte[]>>as("positions-store")
                        .withKeySerde(Serdes.String())
                        .withValueSerde(positionSerde));
```

Notes:
- Name your stores and repartition topics (`Grouped.with("fills-by-position", ...)`,
  `Materialized.as("positions-store")`). Auto-generated names contain operator indexes; inserting
  an operator later renames internal topics and **loses state** on upgrade.
- `exactly_once_v2`: reading the fill, updating the store's changelog and writing to `positions.v1`
  commit in one Kafka transaction. A crash cannot double-count a fill.
- `BigDecimal` for quantities and cost basis; the average-cost division uses an explicit
  `MathContext` (an unbounded `divide` throws on non-terminating decimals).
- The store is queryable (**interactive queries**): an HTTP endpoint could serve positions straight
  from the local store, routing to the instance that owns the key via `KafkaStreams.queryMetadataForKey`.

## 4. Windowing

| Window | Shape | Use |
|---|---|---|
| Tumbling (`TimeWindows.ofSizeWithNoGrace/ofSizeAndGrace`) | fixed, non-overlapping | traded volume per minute |
| Hopping (`.advanceBy`) | fixed size, overlapping | 5-min volume updated every minute |
| Sliding (`SlidingWindows`) | defined by time difference between records | "two fills within 10 s" |
| Session (`SessionWindows`) | gaps of inactivity close a session | user activity bursts |

**Event time vs processing time**: windows use the record timestamp (we set it to `executedAt` in
the producer). **Grace period** accepts out-of-order records up to N after window end; later records
are dropped (and counted in a metric). `suppress(untilWindowCloses)` emits one final result per
window instead of an update per record: needed when downstream must not see partial values, at the
cost of latency and buffer memory.

## 5. Kafka Streams vs a plain consumer (vs Flink)

| Use a plain `@KafkaListener` when | Use Kafka Streams when | Consider Flink (e.g. Amazon Managed Service for Apache Flink) when |
|---|---|---|
| the output is a DB write or an external call | input and output are Kafka topics | very large state, complex event-time processing, SQL over streams |
| logic is per-record, little state | you need aggregations, joins, windows | multiple sources/sinks beyond Kafka, checkpointed exactly-once to external sinks |
| the team knows Spring, not Streams | you want EOS end to end inside Kafka | a separate processing cluster is acceptable |

Costs of Kafka Streams to mention: internal topics (repartition + changelog) to provision and
secure; state restoration time after failover (mitigate with standby replicas and
static membership); RocksDB memory tuning; topology changes need care (state compatibility);
debugging is harder than a listener. For Acme Invest the DB-backed projector
([`PositionProjector`](snippets/src/main/java/com/acme/invest/portfolio/messaging/PositionProjector.java))
is the system of record for positions (queried by APIs, joined with cash in SQL, audited);
Kafka Streams fits **derived** streams such as real-time volume statistics or a positions feed
for other services.

Managed-service note: MSK Express brokers state they "don't yet fully support KStreams API" at the
time of writing; check the current MSK documentation before choosing Express for a Streams-heavy
workload.
