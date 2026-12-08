# Integration services: API Gateway, ALB, SQS, SNS, EventBridge, Step Functions, Kinesis, MSK

Back to [README](README.md). Quota values were checked against AWS docs in December 2026; re-check before quoting.

The question behind every choice: **who owns the message after it is sent, how many consumers are there, do they need order or replay, and what happens on failure?**

---

## 1. Front doors: API Gateway (REST vs HTTP) vs ALB

| Capability | REST API | HTTP API | ALB |
|---|---|---|---|
| Lambda integration | Yes | Yes | Yes (Lambda target group) |
| Containers / private services | Via VPC link (NLB/ALB) | Via VPC link (ALB/NLB/Cloud Map) | Native (IP/instance targets) |
| Authorisation | IAM, Cognito, Lambda authorizer, resource policies, mTLS | IAM, JWT (Cognito or any OIDC), Lambda authorizer, mTLS | OIDC/Cognito authentication on listener rules; otherwise in the app |
| API keys, usage plans, per-client throttling | Yes | No | No |
| AWS WAF | Yes | No (put CloudFront + WAF in front) | Yes |
| Request validation, body transformation, mock integrations | Yes | Parameter mapping only | No |
| Caching | Yes | No | No (use CloudFront) |
| Private (VPC-only) endpoint | Yes | No | Internal ALB |
| Canary releases at the stage | Yes | No | Weighted target groups |
| Response streaming | Yes | No | Yes (it is just HTTP) |
| Pricing shape | Per request (higher) | Per request (lower) | Per hour + capacity units |
| Integration timeout | 29 s default; can be raised for regional and private REST APIs (may require lowering throttle quota) | Check current docs | Idle timeout configurable |

Account-level default throttle for API Gateway is 10,000 requests per second with a burst bucket of 5,000 per region (lower in some newer regions); the RPS part is adjustable. Set **per-route/stage throttles** well below it so one client or route cannot consume the account budget.

**Acme Invest choices:**
- Public customer API in front of Lambda: **REST API** when you need WAF, usage plans for partner API keys, or request validation; **HTTP API** + CloudFront/WAF otherwise.
- Spring Boot services on ECS: **ALB** (with CloudFront + WAF in front for the public part). Adding API Gateway in front of an ALB only makes sense if you need its API management features.

---

## 2. SQS

### Standard vs FIFO

| | Standard | FIFO |
|---|---|---|
| Delivery | At-least-once | Exactly-once processing within the deduplication interval (dedup id or content-based) |
| Ordering | Best effort | Strict within a **message group** |
| Throughput | Very high, effectively unlimited for most uses | Partitioned by message group; per partition up to 300 messages/s per API action without batching, 3,000 with batching (high-throughput mode scales partitions); check regional quotas |
| In-flight messages | Large | 120,000 per queue |
| Lambda batch size | Up to 10,000 | 10 (more in provisioned mode) |

Key settings (Dec 2026 values):

- **Message size:** up to 1 MiB (raised from 256 KB). Larger payloads: store in S3 and send a pointer (claim check).
- **Retention:** 60 seconds to 14 days, default 4 days. DLQs should use the maximum so people have time to investigate.
- **Visibility timeout:** default 30 s, max 12 hours. For Lambda consumers, at least 6 x function timeout.
- **Delay:** up to 15 minutes per message or queue.
- **Long polling** (`WaitTimeSeconds`) to cut empty receives and cost.
- **DLQ + redrive policy:** `maxReceiveCount` (5+ for Lambda consumers). A DLQ must be the same type as its source (FIFO DLQ for a FIFO queue). Use **DLQ redrive** (console/API) to move messages back after a fix.

### Ordering per account without serialising everything

Use FIFO with `MessageGroupId = accountId`. Each account's messages are processed in order; different accounts are spread over partitions and processed in parallel. Do **not** use a single constant group id: you get one ordered lane for the whole system.

### Poison messages

A message that can never succeed (invalid schema, unknown instrument) should reach the DLQ quickly and with context. Log the reason with the message id and receive count; do not swallow it (data loss) and do not retry it forever (blocks FIFO groups).

---

## 3. SNS: fan-out

- Pub/sub push: one publish, many subscribers (SQS, Lambda, HTTP/S, email, SMS, mobile push, Firehose).
- **Subscription filter policies** on message attributes or body, so each subscriber receives only what it needs.
- **SNS + SQS fan-out:** one SQS queue per consuming service, subscribed to the topic. Each service gets its own buffer, retry, DLQ and scaling. This was the classic pattern before EventBridge and is still the cheapest high-volume fan-out.
- **FIFO topics** + FIFO queues for ordered fan-out (subscribers must be FIFO queues).
- Set a DLQ on each **subscription** for delivery failures (e.g., the queue policy was broken).

---

## 4. EventBridge

### Buses and rules

- **Event bus:** receives events (`PutEvents`) from your services, AWS services (default bus) or SaaS partners (partner buses). Acme Invest uses a **custom domain bus** per environment, `acme-invest-domain-events`.
- **Rule:** an **event pattern** (or schedule, legacy) + up to 5 targets. Default quota is 300 rules per bus (adjustable).
- **Event pattern** features: exact values, prefix/suffix, `anything-but`, numeric ranges, `exists`, IP ranges, wildcard, `$or`. See [`order-filled-large-trade.pattern.json`](snippets/eventbridge/order-filled-large-trade.pattern.json).
- **Targets:** Lambda, SQS, SNS, Step Functions, Kinesis, API destinations (any HTTPS endpoint with auth and rate limit), another bus (cross-account/cross-region), and many more. **Input transformers** reshape the event per target.
- **Retry policy and DLQ per target:** set them explicitly (maximum event age and retry attempts) and attach an SQS DLQ for undeliverable events.
- **PutEvents limits:** up to 100 entries and 1 MB total per request; the per-region request rate quota varies by region (adjustable).
- **Archive and replay:** archive all or filtered events with retention; replay a time window back onto the bus after fixing a consumer. Consumers must be idempotent for this to be safe.
- **Schema registry and discovery:** infer schemas from events on a bus and generate Java bindings. Useful, but treat your event contract as code you version (`schemaVersion` field, additive changes only).

Recommended topology: **bus -> rule -> SQS queue per consumer -> Lambda/ECS consumer**. The queue gives each consumer buffering, back-pressure, its own DLQ and redrive, which a direct Lambda target does not.

### EventBridge Pipes

Point-to-point integration: **source -> filter -> enrichment -> target**, without writing glue Lambdas.

- Sources: SQS, Kinesis, DynamoDB Streams, Amazon MQ, MSK, self-managed Kafka.
- Enrichment: Lambda, Step Functions Express, API Gateway, API destinations.
- Targets: most EventBridge targets, including a bus.
- Acme Invest use: **DynamoDB Streams (orders table) -> filter `eventName = INSERT|MODIFY` on status changes -> transform -> domain bus.** This turns the table's change stream into domain events (an outbox without extra code). You pay only for events that pass the filter.

### EventBridge Scheduler

- One-time and recurring schedules (cron or rate) **with time zones** and DST handled, a flexible time window, retries and a DLQ per schedule, and a universal target (almost any AWS API).
- Scales to very large numbers of schedules, so it also suits per-entity timers ("expire this GTC order on date X") where a cron rule per entity would not.
- Acme Invest uses it for end-of-day valuation in `Europe/Berlin` ([Terraform](snippets/terraform/eventbridge/main.tf)) and for order expiry timers.

---

## 5. Step Functions

### Standard vs Express

| | Standard | Express |
|---|---|---|
| Max duration | 1 year | 5 minutes |
| Semantics | Exactly-once workflow execution (a task runs again only if you configure `Retry`) | Async: at-least-once; sync: at-most-once |
| Pricing | Per state transition | Per execution, duration and memory |
| History | Kept by the service (90 days) + optional CloudWatch Logs | Only in CloudWatch Logs if enabled |
| `.sync` (wait for job) and `.waitForTaskToken` (callback) | Yes | No |
| Use for | Business workflows: order saga, onboarding/KYC, corporate actions | High-rate, short, idempotent steps: per-event enrichment, IoT/stream processing |

### Saga orchestration for order placement

A saga replaces a distributed transaction with a sequence of local transactions, each with a **compensating action**. Step Functions is a natural orchestrator: each step is a `Task` with `Retry` for transient errors and `Catch` that routes to compensations in reverse order.

```mermaid
stateDiagram-v2
    [*] --> ValidateOrder
    ValidateOrder --> ReserveCash: VALIDATED
    ValidateOrder --> RejectOrder: invalid / error
    ReserveCash --> RouteToMarket: reserved
    ReserveCash --> RejectOrder: InsufficientFunds
    ReserveCash --> ReleaseCash: other error
    RouteToMarket --> MarkRouted: venue ack (task token)
    RouteToMarket --> CancelAtVenue: timeout / heartbeat lost
    RouteToMarket --> ReleaseCash: venue reject
    CancelAtVenue --> ReleaseCash
    ReleaseCash --> RejectOrder
    RejectOrder --> [*]: Fail OrderRejected
    MarkRouted --> [*]
    CancelAtVenue --> CompensationFailed: retries exhausted
    ReleaseCash --> CompensationFailed: retries exhausted
    CompensationFailed --> [*]: page a human
```

Design points (all visible in [`order-placement-saga.asl.json`](snippets/stepfunctions/order-placement-saga.asl.json)):

- **Every step and every compensation is idempotent**, keyed by `orderId` / `reservationId`, because Lambda tasks can be retried and callers can resend.
- **Compensations tolerate "nothing to undo"**: `ReleaseCash` must succeed even if `ReserveCash` failed half-way.
- **Order of compensation matters:** cancel at the venue before releasing cash, otherwise a late fill hits an account with no reservation.
- **Unknown outcome is its own state.** A routing timeout does not mean "not routed"; it means "maybe routed". The saga cancels and reconciles rather than assuming.
- **Callbacks with task tokens** keep the workflow waiting for the venue ack without polling or paying for compute; `HeartbeatSeconds` detects a dead worker.
- **Retries with exponential backoff and full jitter**, bounded; then a human alert. A saga that cannot compensate must not fail silently.
- Fills arrive later as events and are **not** part of this saga: the saga ends at ROUTED; the order lifecycle continues via `executions.v1` / `FillExecuted`.

Orchestration (Step Functions) vs choreography (services reacting to each other's events): orchestration makes the flow visible, testable and easy to compensate; choreography avoids a central coordinator but the flow exists only in people's heads. For money-moving multi-step flows I prefer orchestration.

---

## 6. Kinesis Data Streams vs Amazon MSK

| | Kinesis Data Streams | Amazon MSK |
|---|---|---|
| API | AWS SDK (KCL for consumers) | Apache Kafka API (any Kafka client, Spring Kafka) |
| Capacity unit | Shard: 1 MB/s or 1,000 records/s write, 2 MB/s read (provisioned); or on-demand mode | Brokers (provisioned, Standard or Express brokers) or MSK Serverless |
| Ordering | Per shard (partition key) | Per partition (key) |
| Retention | 24 hours up to 365 days | Configurable; tiered storage for long retention |
| Max record size | 10 MiB | Broker/topic config (default around 1 MB; tunable) |
| Consumers | Shared 2 MB/s per shard, or enhanced fan-out per consumer | Consumer groups, independent offsets |
| Ecosystem | Firehose, Lambda ESM, Managed Flink | Kafka Connect (MSK Connect), Kafka Streams, Schema Registry (Glue or Confluent), Debezium |
| Auth | IAM | IAM, SASL/SCRAM, mTLS |
| Ops burden | Very low | Low to medium (versions, broker sizing, partitions, rebalancing) |
| Portability | AWS only | Kafka anywhere |

Rule of thumb: an organisation already on Kafka (topics `orders.v1`, `executions.v1`, ...) should use **MSK** so code, skills and tooling carry over. A new AWS-native ingestion or telemetry pipeline with few consumers and Firehose/Flink downstream is simpler on **Kinesis**.

---

## 7. The decision table

| Scenario at Acme Invest | Choice | Reason |
|---|---|---|
| Customer places an order (sync API) | ALB -> `order-service` (ECS), or API Gateway -> Lambda in the serverless variant | Steady load and strict latency favour containers |
| Order lifecycle events for many teams | MSK topic `orders.v1` (core) and/or EventBridge bus (edges) | Kafka for ordered, high-volume, replayable streams; EventBridge for content routing to many small consumers |
| Apply each fill to positions | SQS (per consumer) -> Lambda, idempotent on `fillId` | Buffer, back-pressure, DLQ, partial batch |
| Per-account ordered commands to execution | SQS FIFO, group = `accountId` | Order per account, parallel across accounts |
| Notify on large trades | EventBridge rule (numeric pattern) -> SQS -> Lambda -> SNS/SES/push | Filtering without code |
| Order placement across services with rollback | Step Functions Standard saga | Visible flow, retries, callbacks, compensation |
| Enrich each price tick (high rate, short) | Step Functions Express or plain Lambda on Kinesis/MSK | Cost per execution, no callbacks needed |
| Table changes to domain events | DynamoDB Streams -> EventBridge Pipe -> bus | No dual write, no glue code |
| End-of-day valuation, GTC expiry timers | EventBridge Scheduler | Time zones, per-entity schedules |
| Market data fan-out to many internal services | MSK `prices.v1` (or Kinesis with enhanced fan-out) | Many readers with independent positions |
| Push a statement-ready event to email, SMS and an analytics queue | SNS topic with filtered subscriptions | Push protocols, cheap fan-out |
