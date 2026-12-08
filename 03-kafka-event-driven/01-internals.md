# 01 - Kafka internals: what actually happens on the broker

[Back to README](README.md)

You can use Kafka for years through Spring without knowing any of this. A senior interview is
where that shows. Every section ends with the trade-off you should be able to say out loud.

---

## 1. The mental model in one paragraph

Kafka is a **distributed, partitioned, replicated, append-only log**. A *topic* is a name for a
set of *partitions*. Each partition is an ordered, immutable sequence of records, each with a
monotonically increasing *offset*. Producers append to the end of a partition; consumers read
sequentially and remember *how far they got* (their committed offset). The broker does not track
"delivered" or "acked" per message like a queue does: reading does not delete anything. Data is
removed only by **retention** (time/size) or **compaction** (keep latest per key).

That single design decision explains most of Kafka's behaviour:

| Property | Consequence |
|---|---|
| Log, not queue | Many independent consumer groups can read the same data at their own pace; you can **replay** by resetting offsets. |
| Ordered per partition only | There is **no global order** in a topic. Ordering is a per-key promise you design through the partition key. |
| Consumer stores position | Cheap broker (no per-message state), but *you* own "processed or not" semantics. |
| Sequential disk I/O + page cache + zero-copy | High throughput on commodity disks. |

---

## 2. Brokers, topics, partitions, offsets, segments

- **Broker**: a Kafka server process. A cluster has N brokers; each hosts some partition replicas.
- **Partition**: the unit of parallelism, ordering and replication. One partition is read by at
  most one consumer *within a group* at a time (classic and KIP-848 groups; share groups differ, see section 9).
- **Offset**: position of a record inside a partition. Offsets are per partition, so "offset 42"
  means nothing without the partition number.
- **Segment**: on disk, a partition is a directory of segment files (`.log` data + `.index` offset
  index + `.timeindex`). Only the newest segment (the *active* one) is written to. Retention and
  compaction work on **closed** segments, which is why a record can outlive `retention.ms` until
  its segment rolls (`segment.bytes` / `segment.ms`).

```mermaid
flowchart LR
    subgraph Topic["topic executions.v1 (key = accountId)"]
        direction TB
        P0["Partition 0<br/>offsets 0..9 812"]
        P1["Partition 1<br/>offsets 0..10 204"]
        P2["Partition 2<br/>offsets 0..9 977"]
        P3["Partition 3<br/>offsets 0..10 015"]
    end

    PR["execution-service<br/>producer<br/>partition = hash(accountId) % 4"] --> P0 & P1 & P2 & P3

    subgraph G1["consumer group portfolio-service (3 instances)"]
        C1["consumer 1"]
        C2["consumer 2"]
        C3["consumer 3"]
    end
    subgraph G2["consumer group notification-service (1 instance)"]
        N1["consumer 1"]
    end

    P0 --> C1
    P1 --> C1
    P2 --> C2
    P3 --> C3
    P0 & P1 & P2 & P3 --> N1
```

What the picture says:
- Each group gets **every** record; inside a group each partition has **one** owner.
- With 4 partitions a 5th `portfolio-service` instance would sit idle. Partitions cap parallelism.
- Groups are independent: notification-service lagging does not slow portfolio-service.

---

## 3. Replication, leader, ISR, `min.insync.replicas`, `acks`

Each partition has a **replication factor** (RF), typically 3 across 3 availability zones.
One replica is the **leader** (serves all writes and, by default, reads); the others are
**followers** that fetch from the leader.

**ISR (in-sync replicas)**: the set of replicas that are caught up with the leader (they fetched
within `replica.lag.time.max.ms`). The leader is always in the ISR. A record is **committed**
(and becomes visible to consumers: the *high watermark* moves past it) only once all current ISR
members have it.

The durability triangle:

| Setting | Where | Meaning |
|---|---|---|
| `replication.factor=3` | topic | three copies exist |
| `min.insync.replicas=2` | topic/broker | a write with `acks=all` is rejected (`NotEnoughReplicas`) if fewer than 2 replicas are in sync |
| `acks=all` | producer | leader answers only after all ISR members have the record |

**Why RF=3 + min.insync=2 + acks=all is the standard for money:**
an acknowledged write exists on at least 2 brokers, so losing any one broker loses nothing, and
the cluster still accepts writes with one broker down (2 of 3 in sync). With `min.insync=3` you
would stop accepting writes whenever a single broker restarts (every rolling upgrade).
With `min.insync=1`, `acks=all` degrades silently to "leader only" when followers fall behind.

`acks` options:
- `acks=0`: fire and forget. Fine for metrics, never for money.
- `acks=1`: leader wrote it to its log (page cache). If the leader dies before followers copy it
  and a follower becomes leader, the record is **lost although the producer got success**.
- `acks=all` (`-1`): waits for the ISR. Default since Kafka 3.0 (together with idempotence).

**Unclean leader election** (`unclean.leader.election.enable`, default false): if every ISR member
is gone, should an out-of-sync replica become leader? `true` = availability over consistency, you
lose committed data. For financial topics keep it `false`; an unavailable partition is an incident,
silently lost fills are a regulatory one.

**Durability is replication, not fsync.** Kafka acknowledges after the data is in the page cache
of the ISR members, not after fsync. The bet is that 2-3 machines in different AZs do not lose
power at the same instant. That is why rack/AZ awareness (`broker.rack`) matters: three replicas
in one AZ is one failure domain.

---

## 4. KRaft vs ZooKeeper (current state)

- Historically Kafka stored cluster metadata (brokers, topics, partition leaders, ACLs) in
  **ZooKeeper**, a separate system with its own operations burden and scaling limits (metadata
  changes and controller failover got slow with hundreds of thousands of partitions).
- **KRaft** (KIP-500) replaces ZooKeeper with a Raft quorum of **controllers** inside Kafka. The
  metadata is itself an internal, replicated log (`__cluster_metadata`); brokers replicate it like
  any other log, so failover is fast and the partition ceiling is much higher.
- **Kafka 4.0 (March 2025) removed ZooKeeper entirely.** It is the first major release that runs
  only in KRaft mode. Migrating a ZooKeeper cluster means going through a 3.x bridge release
  (3.9 is the last line with ZooKeeper support) and doing the migration there before moving to 4.x.
- Kafka 4.0 also requires Java 17 for brokers/Connect/tools and Java 11 for clients and Streams,
  and removed the old v0/v1 message formats.
- On AWS: MSK supports KRaft mode for new clusters on recent versions (Express brokers support
  KRaft from 3.9 and list 4.2 among supported versions at the time of writing; check the MSK docs
  for the current matrix before quoting a version).

What to say in an interview: "KRaft removed an external dependency, made controller failover
fast and raised partition limits. New clusters are KRaft-only since 4.0; ZooKeeper is now a
migration topic, not a design choice."

---

## 5. Retention vs log compaction

| | `cleanup.policy=delete` (retention) | `cleanup.policy=compact` |
|---|---|---|
| Keeps | everything younger than `retention.ms` / within `retention.bytes` | at least the **latest record per key** (forever, unless tombstoned) |
| Use for | events/facts: `orders.v1`, `executions.v1` | current state/changelog: `positions.v1`, reference data, Streams changelogs |
| Delete a key | not possible per key | publish a **tombstone** (key + null value); removed after `delete.retention.ms` |
| Consumer guarantee | sees every event in the window | sees the final value per key, may miss intermediate values |

Compaction details that come up:
- The *head* (recent, uncompacted) part of the log still contains duplicates per key; compaction
  only cleans the *tail*. `min.compaction.lag.ms` guarantees consumers a window in which they see
  every update; `max.compaction.lag.ms` bounds how long garbage stays.
- `compact,delete` combines both: latest per key, but nothing older than retention (useful for
  "current state of things that expire").
- Offsets in a compacted topic have **gaps**. Never assume `offset + 1` exists.
- GDPR / right to be forgotten: compaction + tombstones can delete a key's data; with plain
  retention you wait for expiry or use crypto-shredding (encrypt per customer, delete the key).

**Tiered storage** (KIP-405) lets brokers offload closed segments to object storage (S3) so long
retention does not need huge local disks. It is production-ready in recent Kafka versions and
offered by managed services; verify support and limitations (for example with compacted topics)
for your exact version and provider.

---

## 6. Consumer groups and rebalancing

A **consumer group** is a set of consumers sharing a `group.id`. One broker acts as the **group
coordinator** for the group; committed offsets live in the internal compacted topic
`__consumer_offsets`.

A **rebalance** reassigns partitions when membership or subscriptions change (instance starts,
stops, crashes, misses heartbeats, exceeds `max.poll.interval.ms`, partitions added).

### 6.1 Classic protocol, eager rebalancing (the old pain)

All members **revoke all partitions**, rejoin, one member (the *group leader*, a client) computes
the assignment, everybody restarts. During that window **no one in the group consumes**:
stop-the-world. With many instances and frequent deploys this means lag spikes on every deploy.

### 6.2 Classic protocol, cooperative (incremental) rebalancing

`CooperativeStickyAssignor`: only the partitions that actually move are revoked, in two rounds;
everyone else keeps processing. Since Kafka 3.0 the default `partition.assignment.strategy` is
`[RangeAssignor, CooperativeStickyAssignor]`, which lets you upgrade a group from eager to
cooperative with a rolling bounce. For a new service just configure `CooperativeStickyAssignor`.

### 6.3 Static membership (`group.instance.id`)

Give each instance a stable id (pod name). A restart within `session.timeout.ms` is **not** a
membership change, so no rebalance happens; the instance gets the same partitions back. Trade-off:
a truly dead instance is only detected after the session timeout, so its partitions sit unread
for that long. Ideal for rolling deploys on Kubernetes/ECS with stable identities.

### 6.4 The new consumer rebalance protocol (KIP-848)

- **Generally available since Kafka 4.0**; enabled on the broker side by default; clients opt in
  with `group.protocol=consumer` (the client default is still `classic`).
- The **assignment moves to the broker (group coordinator)**. Clients just heartbeat their
  subscriptions and receive their target assignment.
- **No global synchronization barrier**: each member converges to its target incrementally;
  members not affected keep consuming. Rebalances become cheaper and much less disruptive, and a
  slow or misbehaving client can no longer stall the whole group.
- Config changes: `partition.assignment.strategy` is replaced by a server-side assignor
  (`group.remote.assignor`, e.g. `uniform` or `range`); session timeout and heartbeat interval
  are controlled by the broker (group-level configs), not by the client.
- Requires KRaft. When testing with Spring, docs for spring-kafka 3.2 noted that `EmbeddedKafka`
  could not exercise it then; test against a real broker (Testcontainers).
- Kafka Streams has its own server-side protocol (KIP-1071), announced GA "with a limited feature
  set" in Kafka 4.2. Check the docs before relying on it.

### 6.5 Liveness timeouts (classic protocol)

| Setting | Default (verify for your version) | What it detects |
|---|---|---|
| `heartbeat.interval.ms` | 3 s | background heartbeat thread frequency |
| `session.timeout.ms` | 45 s | process dead / network partition (no heartbeats) |
| `max.poll.interval.ms` | 5 min | process alive but **stuck**: too long between `poll()` calls |

Exceeding `max.poll.interval.ms` makes the consumer leave the group; its partitions are reassigned,
and when it finally finishes and tries to commit, the commit fails (`CommitFailedException`):
the batch is reprocessed by someone else. Classic cause: slow DB or HTTP call x `max.poll.records`.

---

## 7. Ordering guarantees and choosing the partition key

Kafka guarantees order **within a partition** only. The default partitioner maps a non-null key
with `murmur2(key) % numPartitions`, so **same key -> same partition -> ordered**, as long as the
partition count does not change.

Choose the key from the question "**which events must be seen in order by the same consumer?**"

| Key candidate | Ordering you get | Risk |
|---|---|---|
| `orderId` | lifecycle of one order is ordered (`OrderPlaced` < `OrderFilled` < `OrderCancelled`) | two orders of the same account can be processed concurrently and out of order: a SELL fill could reach portfolio-service before the BUY fill it depends on |
| `accountId` (Acme Invest choice for `orders.v1`/`executions.v1`) | everything about one account is ordered: cash and positions are updated serially | **hot keys**: an account that trades very actively concentrates load on one partition |
| `isin` | all activity on one instrument ordered (useful for market data, `prices.v1`) | very skewed: a popular ETF gets a large share of traffic |
| no key (null) | none; sticky partitioner spreads batches | only for truly independent events (logs, metrics) |

Acme Invest decision: **`accountId` for orders and executions**, because the consumer that needs
ordering most (portfolio-service: cash and positions) works per account, and retail accounts have
modest, well-spread volume. `orderId` would be fine for an order-tracking consumer but would force
portfolio-service to handle reordering itself.

**Hot keys / skew mitigation**
1. Measure first: per-partition bytes-in and consumer lag show skew immediately.
2. Choose a finer key if the ordering requirement allows it (e.g. `accountId|isin` for positions:
   positions on different instruments are independent).
3. Key salting (`accountId#0..3`): spreads load but **breaks per-account ordering**; only if the
   consumer can tolerate or re-establish order (e.g. via per-aggregate version numbers).
4. Separate topic for special flows (e.g. institutional or market-maker accounts).

**Changing the partition count remaps keys.** After going from 24 to 32 partitions, key X may
move from partition 5 to partition 17. Records already in partition 5 and new ones in 17 are
consumed independently, so for a while X is **not ordered**. Options: over-provision partitions
up front, or create `executions.v2` with the new count and migrate consumers (drain v1 first).

**Ordering inside the producer**: with `enable.idempotence=true` and
`max.in.flight.requests.per.connection <= 5`, retries cannot reorder records. Without
idempotence, `max.in.flight > 1` + retries can reorder (batch 1 fails, batch 2 succeeds, batch 1
retried). See [02-producer.md](02-producer.md).

**Ordering inside the consumer**: as soon as you process records of one partition on multiple
threads, ordering is your problem again. See [03-consumer-and-errors.md](03-consumer-and-errors.md).

---

## 8. Sizing partitions

There is no magic number. Reason from three constraints and take the max:

1. **Consumer parallelism**: partitions >= the maximum number of consumer instances x threads you
   will ever want in the busiest group. You cannot scale a group beyond its partition count.
2. **Throughput**: `partitions >= target throughput / min(per-partition producer throughput,
   per-partition consumer throughput)`. Measure per-partition throughput with your real payloads
   and your real consumer (a consumer that writes to PostgreSQL will be the bottleneck, not Kafka).
3. **Headroom for growth**: because adding partitions breaks key ordering, size for 1-2 years of
   growth. Choose a number with many divisors (12, 24, 48) so it divides evenly across instance
   counts.

Costs of too many partitions:
- More open files and memory on brokers; more replication traffic; longer leader elections after a
  broker failure; more metadata (KRaft raises the ceiling but it is not free).
- Producers spread records over more partitions -> smaller batches -> worse compression and more
  requests.
- More expensive managed services (MSK Serverless and Confluent Cloud price or cap partitions).

A reasonable Acme Invest starting point: 24 partitions for `orders.v1`/`executions.v1` (ample for
6-12 consumer instances and room to grow), more for `prices.v1` which carries far more traffic.

---

## 9. Share groups (Queues for Kafka, KIP-932)

A newer consumption model: a **share group** lets many consumers read the **same partition**
cooperatively, with **per-record acknowledgement**, delivery counts and redelivery on timeout,
like a traditional queue. Kafka 4.0 shipped it as early access; the Kafka 4.2 announcement calls
it production-ready. Trade-off: you lose per-partition ordering, gain parallelism beyond the
partition count. Good for independent work items (sending notifications), not for ledger updates.
Managed-service support lags (MSK Express brokers state it is not yet supported at the time of
writing), so check before designing around it.

---

## 10. Quick self-check

- Why does adding a consumer not always increase throughput? *(partitions cap parallelism; the
  bottleneck may be the downstream DB)*
- What exactly makes a record "committed" on the broker? *(replicated to all ISR members; the
  high watermark advanced)*
- `acks=all` with `min.insync.replicas=1`: is that durable? *(no, can degrade to leader-only)*
- What breaks if you add partitions to `executions.v1`? *(key -> partition mapping; temporary
  reordering per account)*
