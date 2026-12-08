# 06 - Operations, security, multi-region and AWS choices

[Back to README](README.md)

---

## 1. Metrics that matter

You cannot watch hundreds of Kafka metrics. Know these, why they matter, and what you would do.

### Broker / cluster

| Metric (JMX name or MSK equivalent) | Healthy | If not |
|---|---|---|
| `UnderReplicatedPartitions` | 0 | a follower is behind or a broker is down; durability margin reduced. Check broker health, disk, network |
| `UnderMinIsrPartitionCount` | 0 | `acks=all` producers on these partitions are **failing now** (`NotEnoughReplicas`) |
| `OfflinePartitionsCount` | 0 | no leader: partitions unavailable. Page someone |
| `ActiveControllerCount` | exactly 1 in the cluster | controller quorum problem (KRaft) |
| Request latency p99 (`RequestMetrics.TotalTimeMs` for `Produce`, `FetchConsumer`) | stable, low | broker saturated (CPU, disk, network threads) or remote fetches/compaction pressure |
| `RequestHandlerAvgIdlePercent`, `NetworkProcessorAvgIdlePercent` | well above 0 | brokers saturated, add capacity |
| ISR shrink/expand rate | ~0 | flapping replicas: network or GC problems |
| Disk usage per broker | below ~70-80 % | retention/tiering/scale out before disks fill (a full disk takes the broker down) |
| Bytes in/out per broker, partition count per broker | balanced | rebalance partitions (Cruise Control / MSK tooling) |

### Clients

| Metric | Why |
|---|---|
| **Consumer lag** per group/partition (`records-lag-max`; MSK: `MaxOffsetLag`, `SumOffsetLag`, `EstimatedMaxTimeLag`) | the business-facing health signal: "positions are N seconds behind". Alert on time lag and growth |
| Rebalance rate / time in rebalance | frequent rebalances = `max.poll.interval.ms` violations, crashing pods, deploy settings |
| Producer `record-error-rate`, `record-retry-rate` | broker trouble or misconfiguration reaching the app |
| Producer `request-latency-avg`, `buffer-available-bytes` | backpressure from brokers; `send()` about to block |
| DLT publish count | every entry is a business incident for money topics |
| Outbox oldest unpublished age | relay or Kafka problem before consumers even see it |

Tie them to SLOs: e.g. "99 % of fills reflected in positions within 5 s" is measured with
end-to-end latency (`occurredAt` vs processed time) plus lag.

## 2. Capacity planning (back-of-the-envelope)

```
disk      = ingress_bytes/s x 86 400 x retention_days x RF   (+ 30-40 % headroom)
network   = ingress x RF (replication + leader write) + ingress x number_of_consumer_groups (egress)
```

Example: 5 MB/s into `orders.v1` + `executions.v1`, 14 days retention, RF 3:
5 MB/s x 86 400 s = 432 GB/day; x 14 = ~6 TB; x 3 = ~18 TB, plus headroom. Tiered storage or a
shorter local retention changes this a lot; so does compression (measure the real ratio).

Also plan: partitions per broker (providers publish recommended maxima per instance size; check
current MSK guidance), producer and consumer quotas per client id to stop one noisy service from
starving others, and headroom so the cluster still works with one broker (or one AZ) down.

## 3. Security

| Layer | Practice |
|---|---|
| Encryption in transit | TLS client-broker and broker-broker. MSK supports enforcing TLS-only |
| Encryption at rest | disk encryption (MSK uses KMS; use a customer-managed key for regulated data) |
| Authentication | mTLS, SASL/SCRAM, SASL/OAUTHBEARER; on MSK also **IAM** (`AWS_MSK_IAM` mechanism via the `aws-msk-iam-auth` library). Never PLAINTEXT outside a laptop |
| Authorization | Kafka **ACLs** (principal x resource x operation), or IAM policies on MSK (`kafka-cluster:WriteData`, `ReadData`, `DescribeGroup`, `AlterGroup`, ...). Least privilege per service: order-service may WRITE `orders.v1`; portfolio-service may READ it with group `portfolio-service`, nothing more |
| Network | private subnets, security groups / PrivateLink; no public brokers |
| Data | keep PII minimal in events (ids, not names/IBANs); field-level encryption or crypto-shredding where needed; retention aligned with data-protection policy |
| Governance | topics, ACLs and schemas created through IaC + review; `auto.create.topics.enable=false` |

Example ACLs (self-managed, prefixed resources keep them manageable):

```
User:order-service      WRITE, DESCRIBE   Topic:PREFIXED:orders.
User:order-service      WRITE             Topic:portfolio.commands.v1, Topic:execution.commands.v1
User:order-service      READ              Group:order-service
User:portfolio-service  READ              Topic:executions.v1, Topic:orders.v1, Topic:portfolio.commands.v1
User:portfolio-service  READ              Group:portfolio-service
User:portfolio-service  WRITE             Topic:PREFIXED:executions.v1.portfolio-service.
```

Producers using transactions also need `WRITE`/`DESCRIBE` on their `TransactionalId` resource, and
idempotent producers on older brokers needed `IDEMPOTENT_WRITE` on the cluster.

MSK Serverless requires IAM access control and does not support Kafka ACLs.

## 4. Multi-region overview

| Approach | How | Trade-offs |
|---|---|---|
| **Active-passive DR** with MirrorMaker 2 (or MSK Replicator, Confluent Cluster Linking) | asynchronous replication of topics, configs and consumer group offsets to a standby region | RPO > 0 (async lag), failover runbook, offsets differ between clusters (MM2 translates them via checkpoints), producers/consumers must be repointed |
| **Active-active** | each region produces locally; topics replicated both ways (MM2 prefixes remote topics, e.g. `eu-west-1.orders.v1`) | no single writer: ordering and conflicts across regions are your problem; consumers read local + remote topics |
| **Stretched cluster** across regions | one cluster, replicas in several regions | synchronous replication latency on every `acks=all` write; usually only viable across close regions/AZs |

Multi-AZ inside one region (RF 3 over 3 AZs) is the baseline and covers most availability needs.
Cross-region is a business decision driven by RPO/RTO and regulation (data residency: a broker
serving several countries may be **required** to keep some data in-region, which argues for
regional clusters and replicating only what is allowed).

MirrorMaker 2 essentials: runs on Kafka Connect; `MirrorSourceConnector` (data + topic configs),
`MirrorCheckpointConnector` (translated consumer offsets), `MirrorHeartbeatConnector`. Default
replication policy prefixes topics with the source cluster alias to avoid replication loops.

## 5. Amazon MSK vs MSK Serverless vs self-managed

| | MSK Provisioned (Standard brokers) | MSK Provisioned (Express brokers) | MSK Serverless | Self-managed (EC2/EKS, e.g. Strimzi) |
|---|---|---|---|---|
| You manage | broker size/count, EBS storage, configs, scaling, partition rebalancing | broker size/count; storage is managed and elastic | topics and clients only | everything |
| Strengths | full config control, predictable cost at steady load, Kafka Streams/Connect friendly | higher throughput per broker and much faster scaling/partition movement per AWS docs; no storage management | zero capacity planning, pay per throughput/partition, fast start | any version/feature, any plugin, cheapest at large scale if you have the team |
| Limits | storage and broker sizing are your job | 3 AZ only; some configs fixed by guardrails; AWS states incomplete Kafka Streams support and no KIP-932 yet (check) | IAM auth only, no ACLs, quotas on throughput/partitions/retention, little broker config control (check current quotas) | 24/7 ops, upgrades, security patching, on-call |
| Good for | core event backbone with steady load | high-throughput or fast-growing clusters | dev/test, spiky or small workloads, new teams | strong platform team, special requirements |

Also consider Confluent Cloud (fully managed incl. Schema Registry, connectors, Flink) when the
organisation prefers a vendor platform over AWS-native.

## 6. Kafka vs SQS vs SNS vs EventBridge vs Kinesis

| Need | Kafka / MSK | SQS | SNS | EventBridge | Kinesis Data Streams |
|---|---|---|---|---|---|
| Model | partitioned log, consumer groups, replay | queue, per-message ack, delete on consume | pub/sub push fan-out | event bus with rules/routing | partitioned log (shards) |
| Ordering | per partition (key) | FIFO queues per message group; standard: best effort | FIFO topics per group | no ordering guarantee | per shard (partition key) |
| Replay | yes, within retention / compacted forever | no (once deleted, gone) | no | archive and replay feature | yes, within retention |
| Multiple independent consumers | yes, unlimited groups | one consumer type per queue (fan out via SNS) | yes (push to subscribers) | yes (rules to many targets) | yes (enhanced fan-out for dedicated throughput) |
| Throughput / scaling | very high; you size partitions/brokers | very high, automatic | high, automatic | moderate, quota-based; higher latency | high; shards or on-demand mode |
| Ops effort | highest (even with MSK) | none | none | none | low |
| Ecosystem | Connect, Streams, Schema Registry, Debezium | Lambda triggers, DLQ built in | SQS/Lambda/HTTP/e-mail/SMS | 3rd-party SaaS sources, schema discovery, many AWS targets | Lambda, Firehose, Flink |
| Best fit at Acme Invest | **core domain events** (orders, executions, positions, prices), CDC, stream processing | work queues: e.g. document generation jobs, retries for a flaky partner API | fan-out of a few events to heterogeneous subscribers (mobile push) | integration/ops events, SaaS integrations, scheduled rules, cross-account routing | streaming ingestion into analytics when the team is AWS-native and wants no Kafka |

How to argue it in an interview: "Kafka when I need ordered, replayable, multi-consumer event
streams with high throughput and stream processing; SQS when I need a simple durable work queue
with per-message retries and zero ops; SNS/EventBridge for fan-out and routing to heterogeneous
targets; Kinesis as the AWS-native log when we do not want to run Kafka and the ecosystem fits."
Mixed architectures are normal: Kafka as the backbone, SQS for task queues, EventBridge for
integration events. Check current quotas (message size, retention, throughput) in the AWS docs
before quoting numbers.

## 7. Operational runbook snippets

- **Lag growing on `portfolio-service`**: is the DB slow (p99 of the projector transaction)? DLT
  firing? Rebalances (pods restarting, `max.poll.interval.ms`)? One hot partition (lag only on one
  partition = hot key or stuck record)?
- **Replay a consumer**: stop the group, `kafka-consumer-groups --reset-offsets --to-datetime ...
  --execute`, start. Only safe because consumers are idempotent.
- **Poison record blocking a partition** (no ErrorHandlingDeserializer): move the group's offset past
  it (`--shift-by 1` on that partition), then fix the deserializer configuration.
- **Broker replacement / rolling upgrade**: check `UnderReplicatedPartitions` = 0 before each
  broker restart; `min.insync.replicas=2` with RF 3 keeps producers working during the restart.
