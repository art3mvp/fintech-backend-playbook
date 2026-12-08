# Incident response for Acme Invest

Companion to the main [README](README.md). Templates: [runbook](runbooks/order-service-consumer-lag.md),
[postmortem](runbooks/postmortem-template.md).

## 1. The lifecycle

```mermaid
flowchart LR
    D["Detect<br/>alert, canary,<br/>customer report"] --> T["Triage<br/>impact? severity?<br/>declare incident"]
    T --> M["Mitigate<br/>stop the bleeding:<br/>rollback, flag, failover, scale"]
    M --> R["Resolve and recover<br/>root fix, replay,<br/>reconcile data"]
    R --> P["Postmortem<br/>blameless, action items"]
    P -. prevents / detects earlier .-> D
```

| Phase | Goal | Questions to answer | Main signals |
|---|---|---|---|
| Detect | Know before customers tell you | Did an SLO alert, a canary or a business metric move? | Burn-rate alerts, synthetic canaries, business KPIs (orders/min drop) |
| Triage | Size it, decide severity, get the right people | Who is affected? Since when? Is it getting worse? What changed? | Service overview dashboard, deploy/change log, error logs grouped by type |
| Mitigate | Restore service, even without understanding why | What is the fastest SAFE action that ends impact? | Same dashboards, watched to confirm the action worked |
| Resolve / recover | Remove the cause, repair data | Is any data late, lost, duplicated? | Reconciliation queries, DLT contents, traces of affected flows |
| Postmortem | Make the class of incident less likely and faster to detect | Why was it possible? Why not detected sooner? | Timeline built from telemetry |

**Mitigation before diagnosis.** The most common senior-level point: if a deploy happened in the
last hours, roll it back first and investigate on the old version's calm. Understanding the bug is
for later; customers care about the minutes.

### Severity levels (example policy)

| Sev | Definition for Acme Invest | Response |
|---|---|---|
| SEV1 | Customers cannot trade or see wrong balances/positions; data loss suspected; regulatory exposure | Page immediately, incident commander, status page, exec + compliance informed |
| SEV2 | Degraded trading (slow fills, one market/country down, one feature down), workaround exists | Page on-call, incident channel, status page if > 15 min |
| SEV3 | Internal impact, budget slowly burning, no visible customer impact | Ticket, next business day |

### Roles during a SEV1/SEV2

- **Incident commander (IC):** coordinates, decides, does NOT debug. Keeps a timeline.
- **Ops / subject-matter engineers:** investigate and execute mitigations the IC approves.
- **Communications:** status page, customer support, internal stakeholders, on a fixed cadence
  (e.g. every 30 min) even when there is nothing new.

## 2. Worked example 1: consumer lag after a poison message

### Setup

- `execution-service` publishes fills to `executions.v1` (12 partitions, key = `accountId`, so all
  fills of an account are ordered on one partition).
- `order-service` consumes them to move orders to `PARTIALLY_FILLED` / `FILLED`, and emits
  `orders.v1` events (via the outbox) that `portfolio-service` and `notification-service` use.
- Months earlier, after a discussion about "never losing a fill", the order-service listener was
  configured to retry **forever** on any exception. There was no dead-letter topic.

### What happened (all times UTC, invented scenario)

| Time | Event |
|---|---|
| 14:05 | execution-service 2.8 deployed. For fills on a newly onboarded venue it sends `currency: null` on the fee object. |
| 14:31 | First fill from the new venue lands on partition 7. order-service's mapper throws `IllegalArgumentException`. The listener retries the same offset in a loop. |
| 14:31-14:52 | Every later fill on partition 7 (about 1/12 of accounts, any venue) is stuck behind it. |
| 14:40 | Customer support: "my order shows as pending but I got the execution email". (notification-service listens to execution events directly, so the email went out.) |
| 14:52 | `ConsumerLagGrowing` (ticket severity, sum over all partitions > 1000 for 15 min) fires. On-call engineer looks because support also escalated. |
| 14:58 | Dashboard row 3: lag on partition 7 only, its committed offset flat since 14:31. Logs Insights query 4: one offset with 30k+ failures. Incident declared SEV2. |
| 15:05 | Rollback of execution-service. Stops NEW bad fills, but the bad record is already in the topic: partition 7 stays stuck. |
| 15:12 | Hotfix of order-service with the bounded error handler + DLT (`KafkaErrorHandlingConfig`). |
| 15:18 | Bad record dead-lettered; partition 7 drains in 2 minutes. `KafkaRecordsDeadLettered` fires (expected). |
| 16:05 | Mapper fixed to accept null fee currency (fee in instrument currency). DLT record replayed; idempotent on `fillId`. |
| 16:30 | Reconciliation: all orders in `ROUTED`/`PARTIALLY_FILLED` older than 10 min compared with execution-service fill store: consistent. Incident resolved. |

Customer impact: about 47 minutes of invisible fills for roughly 8% of accounts that traded in
that window. No fills lost.

### Which signal revealed what

| Signal | What it showed | What it did NOT show |
|---|---|---|
| HTTP SLOs on order-service (`POST /orders` 5xx, latency) | Nothing. Green throughout. Order placement worked. | The async failure. **HTTP SLOs do not cover asynchronous pipelines.** |
| Time-to-fill histogram (business metric) | Looked NORMAL. Stuck fills were never processed, so never measured. | Survivorship bias: a latency metric only records completed work. |
| App-side record-age metric (`acme.kafka.record.age`) | Also normal for the 11 healthy partitions; silent for partition 7. | Same bias: it measures consumed records. |
| Broker-side consumer lag per partition (kafka_exporter / MSK `MaxOffsetLag`, `EstimatedMaxTimeLag`) | The truth: partition 7 lag rising, offset frozen. | Why. |
| Logs (structured, ECS JSON) | Exception type, topic/partition/offset, 30k repetitions of the same record; also a 40x log volume spike on order-service. | Business impact. |
| Traces | Repeated failing consumer spans linked to the producer span in execution-service 2.8: confirmed which deploy produced the record. | Lag. |
| Customer support contacts | First detection, 9 minutes after impact. | Anything precise. |

### Postmortem highlights (blameless)

Root cause: a contract change in a producer met an unbounded retry policy in a consumer. Neither
deploy alone would have caused an outage.

Contributing factors: no schema/contract test between execution-service and order-service; lag
alert was summed across partitions and had ticket severity; no "stuck partition" alert; no
freshness SLO for the fill pipeline.

Action items:

| # | Action | Type |
|---|---|---|
| 1 | Bounded retries + DLT for every consumer (shared library default), with `acme.kafka.dead.lettered` counter and page alert | prevent |
| 2 | `ConsumerPartitionStuck` alert per partition (lag > 0 and offset not moving) | detect |
| 3 | Freshness SLO: "99% of fills applied to the order within 5 s", alerting on broker-side time lag, not on app-side histograms | detect |
| 4 | Consumer-driven contract tests on `executions.v1` events in the producer's pipeline (schema registry compatibility mode as a second line) | prevent |
| 5 | Runbook `order-service-consumer-lag` with the safe offset-skip procedure | mitigate |
| 6 | "Pending order older than N minutes" business check (reconciliation job emitting a gauge) | detect |

## 3. Worked example 2: DB connection pool exhaustion

Short version, to practise reading signals in order.

**Symptom:** `OrderPlacementLatencyBudgetFastBurn` pages at 09:02 (European market open). A few
minutes later `OrderPlacementErrorBudgetFastBurn` also fires: requests now fail with
`SQLTransientConnectionException` after Hikari's `connectionTimeout` (30 s by default).

**Walk down the dashboard (overview -> dependencies -> runtime):**

1. Row 1: p99 of `POST /orders` from 120 ms to 30 s (flat at the timeout = a pool or lock wait,
   not CPU). Request rate normal: no traffic spike.
2. Row 4: `hikaricp_connections_active` = max (10) on every pod, `hikaricp_connections_pending`
   in the hundreds, acquire time up, `hikaricp_connections_timeout_total` increasing.
   Aurora CPU and `DatabaseConnections` are normal: the database is NOT the bottleneck.
3. Traces of slow requests: the JDBC span starts late, and inside the transaction there is an
   `http.client` span to `pricing-service` taking 2-8 s.
4. Change log: yesterday's release moved the reference-price lookup INSIDE the `@Transactional`
   method. Each request now holds a connection while waiting on pricing-service, which is slow at
   market open.

**Mitigation:** roll back. Do NOT raise `maximum-pool-size` reflexively: pods x pool size must stay
below Aurora's `max_connections`, and a bigger pool only lets more requests wait on pricing-service.

**Lessons:** no remote calls inside a DB transaction; time-outs and a circuit breaker on
pricing-service; the `HikariPoolSaturated` cause-alert (ticket) helps triage but the page came,
correctly, from the symptom.

## 4. On-call hygiene

- Every page must be actionable, urgent, and have a runbook. If the right reaction to a page is
  "ignore it", delete or downgrade the alert in the same week.
- Track pages per shift. More than a couple of off-hours pages per week is a reliability bug for
  the team to fix, not a personal endurance test.
- Hand-over at shift change: open incidents, silences, risky deploys planned.
- Silences always have an expiry and a reason.
- Review alerts quarterly: which fired, which were actionable, which incidents had NO alert.
- Error budget policy: when a service exhausts its budget, feature work yields to reliability work
  until it recovers. Agreed with product BEFORE it happens.
