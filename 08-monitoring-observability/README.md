# 08 - Monitoring and observability for Spring Boot microservices on AWS with Kafka

## What you must be able to say

1. I alert on **symptoms users feel** (SLO burn rate on errors and latency, freshness of async pipelines) and use **causes** (pool saturation, GC, lag per partition) to diagnose, not to page.
2. Metrics answer "is something wrong and how much", traces answer "where", logs answer "why"; they are joined by a **traceId** and a business **correlationId** that cross HTTP, Kafka headers and the outbox.
3. Micrometer + the Observation API give me timers, counters, spans and log correlation from one instrumentation point; **tags must be low-cardinality** or I pay in money and query speed.
4. Liveness checks only the process, readiness checks what this instance needs to serve traffic, and HTTP SLOs are blind to Kafka: I watch **broker-side lag per partition** and the **age of the oldest outbox event**.
5. In an incident I mitigate first (rollback, flag, DLT), then diagnose, then run a blameless postmortem whose action items fix the system.

---

## Contents

| Part | Where |
|---|---|
| Concepts: monitoring vs observability, pillars, RED/USE/golden signals, SLOs, burn rate, cardinality | [Sections 1-4](#1-monitoring-vs-observability) |
| Telemetry pipeline diagram | [Section 5](#5-the-telemetry-pipeline) |
| Metrics with Micrometer and Actuator | [Section 6](#6-metrics) |
| Logs | [Section 7](#7-logs) |
| Tracing with OpenTelemetry and Micrometer Tracing | [Section 8](#8-tracing) |
| Health probes and graceful shutdown | [Section 9](#9-health-probes-and-graceful-shutdown) |
| Alerting, dashboards, on-call | [Section 10](#10-alerting-and-dashboards) |
| Incident response + two worked incidents | [incident-response.md](incident-response.md) |
| AWS services and commercial tools mapping | [aws-and-vendors.md](aws-and-vendors.md) |
| Spring Boot 4 differences | [Section 11](#11-spring-boot-4-what-changes) |
| Snippet index | [Section 12](#12-snippet-index) |
| Common mistakes / red flags | [Section 13](#13-common-mistakes--red-flags) |
| Interview questions | [Section 14](#14-interview-questions) |
| 60-second script | [Section 15](#15-explain-it-in-60-seconds) |

Versions: written against the **Spring Boot 3.5.x** line (Micrometer 1.15 / Micrometer Tracing 1.5
generation), Java 21. Spring Boot 4.x is current at the time of writing and
renames some properties: see section 11. Property names in the snippets were checked against the
3.5 reference documentation.

---

## 1. Monitoring vs observability

**Monitoring** = watching a predefined set of signals and alerting when they cross known
thresholds. It answers questions you thought of in advance ("is the 5xx ratio above 1%?").

**Observability** = a property of the system: how well you can understand its internal state from
the telemetry it emits, including for questions you did NOT anticipate ("why are only SELL LIMIT
orders for German ISINs from the iOS app slow since 14:05?"). It needs high-dimensional data
(spans and structured logs with many attributes) and the ability to slice it freely.

Why the distinction matters in practice: dashboards and alerts (monitoring) catch the known
failure modes; distributed systems fail in new combinations, and then you need to explore
(observability). You need both; monitoring is built on top of the same telemetry.

### The pillars (and the fourth one)

| Signal | Best at | Weak at | Cost profile |
|---|---|---|---|
| **Metrics** | Cheap aggregates over time, alerting, trends, SLOs | Explaining a single request; high-cardinality detail | Proportional to number of series, not traffic |
| **Logs** | The "why" for one event: error details, business decisions | Aggregation at scale, cost at high volume | Proportional to traffic and verbosity |
| **Traces** | The "where": which hop, which call, in what order, how long | Long-term trends (sampled) | Proportional to traffic x sampling rate |
| **Profiles** (continuous profiling) | "Which code burns CPU / allocates / blocks" in production | Business context | Low overhead sampling (JFR, async-profiler) |

Correlation is what turns four data sets into one tool: exemplars on metrics point to traces,
logs carry traceId/spanId, spans carry the same resource attributes (service, version, env) as
metrics and logs.

---

## 2. RED, USE and the four golden signals

| Method | Applies to | Signals | Acme Invest example |
|---|---|---|---|
| **RED** (request-driven services) | Every API and every consumer | **R**ate, **E**rrors, **D**uration | `POST /orders`: req/s, 5xx ratio, latency histogram. Kafka listener on `executions.v1`: records/s, failures, processing time |
| **USE** (resources) | Pools, CPUs, disks, queues | **U**tilisation, **S**aturation, **E**rrors | Hikari pool: active/max (U), pending threads (S), timeouts (E). Same for Tomcat threads, Kafka partitions per consumer |
| **Four golden signals** (Google SRE) | User-facing service | Latency, Traffic, Errors, **Saturation** | RED + "how full": pool pending, heap after GC, consumer lag as queue saturation |

How to use them together: RED on every service boundary tells you **that** a service is unhealthy;
USE on its resources tells you **why**. The golden signals add saturation to RED, which is what
predicts the next incident (lag growing, pool nearly full) before errors appear.

Two subtleties interviewers like:

- **Latency of errors vs successes:** a fast 500 (fail-fast) lowers average latency. Track
  latency per outcome, or look at the success latency for the latency SLO.
- **Async work has no request latency:** for Kafka pipelines, "duration" is **end-to-end age**
  (now minus event time), and "saturation" is **lag**. HTTP RED never sees them.

---

## 3. SLI, SLO, SLA, error budgets, burn rate

| Term | Definition | Acme Invest example |
|---|---|---|
| **SLI** (indicator) | A measured ratio of good events to valid events | Ratio of `POST /orders` that did not return 5xx |
| **SLO** (objective) | Target for an SLI over a window | 99.9% over 30 rolling days |
| **SLA** (agreement) | Contractual promise with consequences; looser than the SLO | Promise to a B2B partner using our API, with service credits |
| **Error budget** | 1 - SLO: the allowed amount of bad events | 0.1% of requests in 30 days (about 43 minutes of total outage) |

Choosing SLIs for a broker (designs, not standards):

| User journey | SLI | Target (example) |
|---|---|---|
| Place an order | Availability: non-5xx `POST /orders` / all valid requests | 99.9% / 30d |
| Place an order | Latency: requests completed in <= 300 ms | 99% / 30d |
| See my execution | **Freshness**: fills applied to the order within 5 s of execution | 99% / 30d |
| See my portfolio | Availability + latency of `GET positions` | 99.5%, 95% <= 500 ms |
| Prices | Staleness: quotes older than 2 s shown to the user | < 0.5% of quote reads |

Rules of thumb: measure as close to the user as possible (load balancer or edge rather than
inside the app, which misses requests that never reached it); exclude invalid events (4xx from
validation are the client's outcome, not our failure); fewer SLOs, each owned and reviewed.

### Error budget policy

The budget is a **decision tool**: while budget remains, the team ships features and takes risks;
when it is exhausted, priority shifts to reliability work until it recovers. Agree on this with the
product owner beforehand, otherwise the SLO is a number nobody acts on.

### Burn rate and multi-window alerting

- **Burn rate** = observed error ratio / error-budget ratio. Burn rate 1 spends the whole budget in
  exactly the SLO window; burn rate 14.4 spends it in 30d / 14.4 = 50 hours.
- Why not alert on "error ratio > 0.1%"? Too sensitive for short blips (pages for 30 seconds of
  errors), and too slow for disasters if you add a long `for:`.
- **Multi-window, multi-burn-rate** (Google SRE workbook): page when a significant fraction of
  the budget is being consumed quickly, confirmed by a short window so the alert stops quickly
  after recovery.

| Severity | Long window | Short window | Budget consumed | Burn rate | Error ratio threshold (SLO 99.9%) |
|---|---|---|---|---|---|
| page | 1 h | 5 min | 2% | 14.4 | 1.44% |
| page | 6 h | 30 min | 5% | 6 | 0.6% |
| ticket | 3 d | 6 h | 10% | 1 | 0.1% |

Derivation: `burn = budget_fraction x SLO_window / alert_window`, e.g. `0.02 x 720 h / 1 h = 14.4`.
Run [`tools/BurnRateTable.java`](tools/BurnRateTable.java) (`java tools/BurnRateTable.java 0.999 30`)
to regenerate the table for any SLO; the rules are in
[`acme-invest-recording-rules.yaml`](snippets/observability/prometheus/acme-invest-recording-rules.yaml)
and [`acme-invest-alerts.yaml`](snippets/observability/prometheus/acme-invest-alerts.yaml).

Latency SLOs are burn-rate alerted the same way if the SLI is a **ratio** ("requests <= 300 ms /
all requests", computed from the `le="0.3"` histogram bucket), not a percentile. That is why the
config declares explicit SLO buckets (`management.metrics.distribution.slo`).

Low-traffic caveat: at 3 a.m. with 20 requests per hour, one error is a 5% ratio. Add a minimum
request-rate guard, use longer windows, or synthetic traffic.

---

## 4. Cardinality and cost

**Cardinality** = the number of distinct time series of a metric = product of the distinct values
of each tag. `http.server.requests` with 20 URIs x 5 methods x 10 statuses x 4 outcomes x 30 pods
is already 120,000 potential series (fewer in practice; most combinations never occur).

What happens when it explodes: Prometheus/AMP memory and query time grow, scrapes time out,
CloudWatch bills each dimension combination as a separate custom metric, dashboards become slow.

| Never a metric tag | Why | Put it instead in |
|---|---|---|
| `orderId`, `accountId`, `userId`, `traceId` | Unbounded | Span attribute (high-cardinality key value), log field, exemplar |
| ISIN / instrument | Tens of thousands of values | Logs/traces; or a separate, bounded "top N instruments" metric |
| Raw URI (`/orders/3f2c...`) | One series per id | URI template (`/orders/{orderId}`): use `RestClient` URI variables |
| Exception message | Free text | Exception class name as tag (bounded), message in the log |
| Client IP, user agent | Unbounded | Logs |

Guard rails in [`ObservabilityConfig.java`](snippets/order-service/src/main/java/com/acme/invest/order/observability/ObservabilityConfig.java):
`MeterFilter.maximumAllowableTags` caps a tag, `ObservationPredicate` drops probe/scrape traffic.

Other cost levers: histograms multiply series by the number of buckets (enable them only on
meters you will query by percentile, and cap with `maximum-expected-value`); log volume is usually
the largest bill (levels, sampling, retention); trace cost scales with sampling rate.

---

## 5. The telemetry pipeline

```mermaid
flowchart LR
    subgraph POD["EKS pod: order-service"]
        APP["Spring Boot app<br/>Micrometer + Observation API<br/>Micrometer Tracing (OTel bridge)<br/>structured JSON logs"]
        COL["ADOT / OTel collector sidecar<br/>memory_limiter, redact, batch"]
        APP -- "OTLP traces :4318" --> COL
        COL -- "scrape /actuator/prometheus :8081" --> APP
    end
    APP -- "stdout JSON (ECS)" --> FB["Fluent Bit DaemonSet"]
    FB --> CWL["CloudWatch Logs<br/>Logs Insights, metric filters"]
    COL -- "remote write (SigV4)" --> AMP["Amazon Managed Prometheus<br/>recording + alert rules"]
    COL -- "traces" --> GW["Collector gateway tier<br/>tail sampling"]
    GW --> XR["AWS X-Ray / trace backend"]
    AWSM["ALB, MSK, Aurora, DynamoDB<br/>vended metrics"] --> CWM["CloudWatch metrics + alarms"]
    CAN["CloudWatch Synthetics canary<br/>place + cancel test order"] --> CWM
    AMP --> AMG["Amazon Managed Grafana<br/>dashboards"]
    CWM --> AMG
    XR --> AMG
    CWL --> AMG
    AMP -- "alerts" --> AM["Alert manager"]
    CWM -- "alarms" --> SNS["SNS"]
    AM --> PG["Pager / chat<br/>with runbook link"]
    SNS --> PG
```

Design choices to defend:

- **The app only talks to a local collector.** Backend changes (X-Ray to another vendor) are
  collector config, not a redeploy of 30 services. The collector also batches, retries, redacts PII
  and protects the app from a slow backend.
- **Logs go through stdout**, not an appender that calls an API: the app never blocks on the
  logging backend, and logs survive if the pipeline hiccups (node-level buffer).
- **Two alerting paths** (AMP for app SLOs, CloudWatch for managed services and canaries): if the
  app's telemetry pipeline dies, the ALB 5xx alarm and the canary still fire.
- Collector config: [`collector-config.yaml`](snippets/observability/otel-collector/collector-config.yaml).

---

## 6. Metrics

### Micrometer meter types

| Type | What it is | Use for | Trap |
|---|---|---|---|
| `Counter` | Monotonic count | Orders placed/rejected, DLT records | Never decrement; query with `rate()`/`increase()`, not raw values |
| `Timer` | Count + total time + max (+ optional histogram/percentiles) | Latency of anything | `max` is a decaying max over a short window, not all-time |
| `DistributionSummary` | Like Timer but for non-time values | Order notional, batch sizes, payload bytes | Choose a base unit; values are doubles (never for accounting) |
| `Gauge` | Instantaneous value sampled at scrape time | Outbox backlog, pool size, queue depth | Holds a **weak reference**: keep the observed object strongly referenced; the function runs on every scrape, keep it cheap |
| `LongTaskTimer` | Duration of in-flight tasks | Long batch jobs, active saga steps | Created automatically for observations (`*.active`) |
| `FunctionCounter` / `FunctionTimer` | Wrap a counter maintained elsewhere | Library stats (cache hits) | Same weak reference rule |

### Percentiles vs histograms

- **Client-side percentiles** (`publishPercentiles(0.99)`): computed inside each JVM. Cheap to query,
  but **cannot be aggregated**: the average of the p99 of 10 pods is not the p99 of the service.
- **Histograms** (`publishPercentileHistogram()` or `management.metrics.distribution.percentiles-histogram.<name>=true`):
  export bucket counters; the backend computes `histogram_quantile(0.99, sum by (le)(rate(..._bucket[5m])))`
  across pods, endpoints, any slice. More series (one per bucket), so enable selectively.
- **SLO buckets** (`serviceLevelObjectives(...)` / `management.metrics.distribution.slo.<name>`): add
  exact bucket boundaries at your thresholds, which makes "fraction of requests under 300 ms" exact
  and burn-rate friendly.

### Tags

- Common tags for every meter (`management.metrics.tags.application/env/region`) let one dashboard
  serve all services and environments.
- Every tag value must come from a closed set (enums, MIC codes, currency codes, URI templates).
- Keep tag keys identical across services (`application`, not `app` in one and `service` in another).

Custom business metrics: [`OrderMetrics.java`](snippets/order-service/src/main/java/com/acme/invest/order/observability/OrderMetrics.java),
outbox gauges: [`OutboxMonitor.java`](snippets/order-service/src/main/java/com/acme/invest/order/outbox/OutboxMonitor.java).

### Spring Boot Actuator endpoints

| Endpoint | Purpose | Exposure in prod |
|---|---|---|
| `/actuator/health` (+ `/liveness`, `/readiness`, custom groups) | Probes, load balancer checks, humans | Yes (details only when authorised) |
| `/actuator/prometheus` | Scrape target | Yes, management port only, not via the public ALB |
| `/actuator/metrics/{name}` | Ad-hoc inspection of one meter | Optional |
| `/actuator/info` | Build/git info (version, commit) | Yes |
| `/actuator/loggers` | Change log levels at runtime | Only behind auth: powerful during incidents |
| `/actuator/env`, `/configprops`, `/heapdump`, `/threaddump` | Diagnostics | Never public: may leak secrets/PII |

By default only `health` is exposed over HTTP. Put actuator on a separate `management.server.port`
so network policy (security group, Kubernetes NetworkPolicy) keeps it internal.

### Prometheus scraping vs CloudWatch

Short version (details and EMF in [aws-and-vendors.md](aws-and-vendors.md)): Prometheus pulls,
which gives a free "target down" signal and aggregatable histograms with PromQL; CloudWatch is push,
natural for Lambda and AWS-vended metrics, billed per custom metric. A common split is app metrics
in Amazon Managed Prometheus, AWS-managed services in CloudWatch, Grafana on top of both.

### Business metrics for a broker

| Metric | Type | Tags (bounded) | Why it matters |
|---|---|---|---|
| `acme.orders.placed` | Counter | side, type | Is anyone trading? A drop to zero during market hours is an incident even with no errors |
| `acme.orders.rejected` | Counter | type, reason (enum) | A rejection spike after a deploy is usually a bug, not customers |
| `acme.order.time.to.fill` | Timer + histogram | type, venue | The latency the customer actually feels |
| `acme.saga.failures` | Counter | saga, step | Compensations = money temporarily inconsistent |
| `acme.outbox.pending` / `acme.outbox.oldest.age` | Gauge | - | Age is the alertable one: "downstream is N seconds behind" |
| `acme.kafka.record.age` | Timer + histogram | topic | End-to-end freshness, as seen by the consumer |
| consumer lag per partition | broker-side gauge | group, topic, partition | The only signal that sees a **stuck** consumer |
| `acme.kafka.dead.lettered` | Counter | topic, exception class | Every dead-lettered fill is an order in the wrong state |
| Pending orders older than N minutes | Gauge from a reconciliation job | status | Catches everything the other metrics miss |

Beware survivorship bias: a latency metric only records **completed** work. If a partition is
stuck, time-to-fill and record-age look perfect. Always pair them with a backlog/lag metric.

### Platform metrics worth watching

| Area | Prometheus names (Micrometer naming) | Watch for |
|---|---|---|
| HTTP server | `http_server_requests_seconds_{count,sum,bucket}` tags `uri`, `method`, `status`, `outcome`, `exception` | RED per endpoint; `outcome="SERVER_ERROR"` |
| HTTP client | `http_client_requests_seconds_*` tag `client_name`, `uri` | Downstream latency/errors seen from the caller |
| Hikari | `hikaricp_connections_active`, `_idle`, `_pending`, `_max`, `_timeout_total`, `hikaricp_connections_acquire_seconds` | `pending > 0` sustained, acquire time growing, any timeouts |
| JVM memory/GC | `jvm_memory_used_bytes{area="heap"}`, `jvm_gc_pause_seconds_*`, `jvm_memory_usage_after_gc*` (heap pressure; check the exact suffix on `/actuator/prometheus`) | Heap after GC trending up (leak), GC time share > ~10% |
| Threads | `jvm_threads_live_threads`, `jvm_threads_states_threads`, Tomcat `tomcat_threads_busy_threads` (needs `server.tomcat.mbeanregistry.enabled=true`) | Busy = max (saturation); BLOCKED threads |
| Process/container | `process_cpu_usage`, `system_cpu_usage`, container CPU throttling (from cAdvisor / Container Insights) | Throttling explains latency that the JVM cannot see |
| Kafka consumer client | `kafka_consumer_fetch_manager_records_lag_max`, `kafka_consumer_coordinator_rebalance_total`... (KafkaClientMetrics) | Rebalances, lag seen by the client |
| Kafka producer client | `kafka_producer_record_error_total`, `kafka_producer_request_latency_avg`, buffer available bytes | Send errors, `buffer.memory` exhaustion |
| Spring Kafka | `spring_kafka_listener_seconds_*`, `spring_kafka_template_seconds_*` (observation timers) | Listener processing time and failures |

Kafka client metric names above are as rendered from `KafkaClientMetrics`; confirm them on your
`/actuator/prometheus` output, since they follow the Kafka client version.

Client-side lag (`records_lag_max`) disappears when the consumer is dead, so it cannot alert on
"the consumer is gone". **Broker-side lag** (kafka_exporter, MSK `MaxOffsetLag` /
`EstimatedMaxTimeLag`) keeps reporting. Use both.

**Exemplars**: with Micrometer Tracing on the classpath and the OpenMetrics scrape format, Spring
Boot attaches trace ids to histogram samples, so a latency spike on a Grafana panel links straight
to a slow trace.

---

## 7. Logs

### Structured JSON logging (Spring Boot 3.4+)

Since 3.4, Spring Boot writes JSON logs natively, no extra encoder dependency:

```yaml
logging:
  structured:
    format:
      console: ecs        # ecs | gelf | logstash | fully-qualified class of a StructuredLogFormatter
    ecs:
      service:
        name: order-service
        environment: prod
    json:                 # 3.4+: include / exclude / rename / add members
      add:
        team: trading-core
```

All MDC entries become JSON members, so `traceId`, `spanId` (added by Micrometer Tracing) and our
`correlationId` are queryable fields. With the SLF4J 2 fluent API, `addKeyValue` adds structured
fields without string formatting (check that your Boot version's formatter includes key-values;
the current reference docs say it does). Stack-trace shaping properties
(`logging.structured.json.stacktrace.*`) exist in recent versions; check yours.

An `order-service` line looks roughly like this (exact members depend on the format and version):

```json
{"@timestamp":"2026-12-08T14:31:02.418Z","log.level":"INFO","process.thread.name":"tomcat-handler-42",
 "log.logger":"com.acme.invest.order.application.PlaceOrderService","message":"Order accepted",
 "traceId":"4bf92f3577b34da6a3ce929d0e0e4736","spanId":"00f067aa0ba902b7",
 "correlationId":"c7d1e0b2-5f0a-4c3e-8d2a-9b1f6e4a7c33","orderId":"3f2c9a4e-6a2b-4d8e-9a51-0c6f2b7d1e10",
 "type":"LIMIT","service.name":"order-service","service.environment":"prod","team":"trading-core"}
```

Why JSON: no regex parsing in the pipeline (fragile, breaks on multi-line stack traces), fields are
typed and indexable, and Logs Insights / Loki / Splunk can filter on `orderId` directly.

### MDC and correlation across HTTP and Kafka

```mermaid
sequenceDiagram
    participant App as Mobile app
    participant OS as order-service
    participant DB as Aurora (orders + outbox)
    participant R as Outbox relay
    participant K as Kafka orders.v1
    participant ES as execution-service
    App->>OS: POST /orders  X-Correlation-Id: c7d1..., traceparent (optional)
    Note over OS: CorrelationIdFilter -> MDC.correlationId<br/>Micrometer Tracing -> MDC.traceId/spanId
    OS->>DB: INSERT order + INSERT outbox_event(correlation_id, traceparent)
    OS-->>App: 202 Accepted  X-Correlation-Id: c7d1...
    R->>DB: poll unpublished events
    Note over R: no request MDC on this thread:<br/>headers come from the outbox row
    R->>K: record headers: acme-correlation-id, traceparent
    K->>ES: consume
    Note over ES: RecordInterceptor -> MDC.correlationId<br/>listener observation continues the trace
```

- HTTP inbound: [`CorrelationIdFilter`](snippets/order-service/src/main/java/com/acme/invest/common/correlation/CorrelationIdFilter.java)
  validates the incoming id (blocks log injection), puts it in the MDC, echoes it in the response,
  and always removes it in `finally`.
- Kafka outbound (direct sends): [`CorrelationIdProducerInterceptor`](snippets/order-service/src/main/java/com/acme/invest/common/correlation/CorrelationIdProducerInterceptor.java).
- Kafka inbound: [`CorrelationIdRecordInterceptor`](snippets/order-service/src/main/java/com/acme/invest/common/correlation/CorrelationIdRecordInterceptor.java),
  which also records record age.
- **Outbox caveat:** the relay runs on its own thread with no request context, so the outbox row
  must store `correlation_id` and `traceparent`; the relay copies them into headers. Otherwise every
  event after the outbox starts a new trace and loses its correlation id.
- Alternative to the hand-written parts: **W3C baggage** (`management.tracing.baggage.remote-fields`
  + `correlation.fields`) propagates a field through HTTP and Kafka headers and into the MDC
  automatically. It depends on tracing being enabled and on every hop propagating baggage.

**Trace id vs correlation id:** the trace id is technical, created by the tracer, may be sampled
out, and breaks at boundaries that do not propagate context (batch jobs, third parties). The
correlation id is a business identifier you control and store with the order. Use both.

### Log level policy

| Level | Meaning | Acme examples |
|---|---|---|
| ERROR | Something failed that needs a human eventually; the system could not do what it should | Record dead-lettered, saga compensation failed, unexpected exception -> 500 |
| WARN | Unexpected but handled; may become an error if repeated | Retry of a Kafka record, fallback price used, slow downstream |
| INFO | Business-significant events, one or a few per request | Order accepted/rejected, order filled, service started with version X |
| DEBUG | Developer detail, off in prod by default | Payloads (sanitised), SQL timings |
| TRACE | Very fine-grained | Never in prod |

Rules: **expected business outcomes are not errors** (insufficient funds is INFO); one ERROR per
failure, not one per layer (log OR rethrow, not both); change levels at runtime through
`/actuator/loggers` during an incident, then revert.

### What must never be logged

- **Secrets:** passwords, API keys, private keys, DB credentials, signed URLs.
- **Tokens:** bearer/JWT access and refresh tokens, session cookies, OTPs, password-reset links.
- **PII and financial personal data:** names, emails, phone numbers, addresses, dates of birth,
  national ID / tax numbers, IBANs and card numbers, full request bodies of onboarding/KYC.
  Use pseudonymous internal ids (accountId) instead.
- **Whole objects via `toString()`:** a record with a new field can start leaking silently. Override
  `toString()` on sensitive types or log explicit fields.

Defence in depth: code review + tests on log output, a redaction processor in the collector,
periodic leak queries (Logs Insights query 8 in [`logs-insights-queries.md`](snippets/observability/cloudwatch/logs-insights-queries.md)).
A leaked secret in logs means **rotate the secret**, not just delete the lines.

### Sampling and retention

- Never sample ERROR/WARN or audit-relevant logs. Sample or rate-limit repetitive INFO/DEBUG (e.g.
  a hot loop logging the same retry thousands of times per minute, which is exactly what a poison
  message does).
- Retention by purpose: short (days to weeks) for debug-level application logs in the hot store,
  longer in cheaper storage (S3 via subscription/export) for investigations. Set it explicitly on
  every CloudWatch log group (the default keeps logs forever).
- **Logs are not the audit trail.** Order history and regulatory records belong in a durable,
  access-controlled store (event store, audit table), with retention defined by compliance; log
  pipelines drop, sample and expire data by design.

---

## 8. Tracing

### Concepts

| Concept | Meaning |
|---|---|
| **Trace** | The whole tree of work for one request or flow, identified by a 16-byte trace id |
| **Span** | One unit of work (HTTP call, DB query, Kafka send/receive) with start, duration, status, attributes, events; has a parent span id |
| **Span kind** | SERVER, CLIENT, PRODUCER, CONSUMER, INTERNAL: lets backends draw service maps |
| **Context propagation** | Carrying trace id + parent span id across process boundaries in headers, and across threads in-process |
| **W3C `traceparent`** | `00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01` = version - trace id (32 hex) - parent span id (16 hex) - flags (`01` = sampled) |
| **`tracestate`** | Vendor-specific extra data, propagated alongside |
| **Baggage** | Key-values propagated with the context to all downstream services (`baggage` header). Not automatically span attributes. Never put PII in it: it goes to every downstream, including third parties |
| **Resource** | Attributes of the emitting process (`service.name`, `service.version`, `deployment.environment`) |
| **Span links** | Connect a span to spans of other traces, e.g. a batch consumer processing records from many traces |

### Micrometer Tracing vs the OpenTelemetry Java agent

| | Micrometer Tracing (bridge to OTel) + Boot auto-config | OTel Java agent (`-javaagent`) |
|---|---|---|
| How | Library; Spring's own instrumentation via the Observation API | Bytecode instrumentation of many libraries at load time |
| Coverage | Spring MVC/WebFlux, RestClient/WebClient, Spring Kafka, JDBC (with extras), `@Observed` | Very broad, including libraries Spring does not instrument |
| Config | Spring properties, beans, tests | Agent flags/env vars, separate from app config |
| Risks | Gaps where a library is not instrumented | Version coupling with instrumented libraries, startup overhead, conflicts with other agents, AOT/native friction |
| One instrumentation point for metrics + traces | Yes (Observation) | Traces + its own metrics; Micrometer metrics separately |

For a Spring Boot shop, Micrometer Tracing with the OTel bridge and OTLP export is the natural
default; the agent is a good fit when you need zero-code coverage of libraries. **Do not run both
on the same code paths** or you get duplicate spans.

Dependencies (Boot 3.x): `spring-boot-starter-actuator`, `io.micrometer:micrometer-tracing-bridge-otel`,
`io.opentelemetry:opentelemetry-exporter-otlp`. Endpoint: `management.otlp.tracing.endpoint`.

### Propagation through Kafka and async code

- **Kafka:** with `spring.kafka.template.observation-enabled=true` the producer creates a
  PRODUCER span and writes `traceparent` into the record headers; with
  `spring.kafka.listener.observation-enabled=true` the listener extracts it and creates a CONSUMER
  span in the same trace, and the MDC gets the traceId for every log line in the listener.
  Enabling observation replaces Spring Kafka's plain Micrometer timers with observation-managed ones.
- **Outbox:** store `traceparent` with the event, as above.
- **Threads:** context lives in ThreadLocals. Use the auto-configured executors and register a
  `ContextPropagatingTaskDecorator` (see `ObservabilityConfig`) for `@Async`; for
  `CompletableFuture.supplyAsync(...)` pass a context-propagating executor, never the common pool.
  Reactor: `spring.reactor.context-propagation=auto`.
- **HTTP clients:** build `RestClient` / `WebClient` / `RestTemplate` from the auto-configured
  builders; `RestClient.create()` bypasses instrumentation and propagation.

### Sampling strategies

| Strategy | Decided | Pros | Cons |
|---|---|---|---|
| Head, probabilistic (`management.tracing.sampling.probability`, default 0.1 in Boot) | At the root span; children follow the parent's decision (parent-based) | Cheap, simple, consistent across services | Keeps 10% of errors too: the interesting trace is often dropped |
| Tail-based (collector `tail_sampling`) | After the trace completes | Keep 100% of errors and slow traces + a small baseline | Collector must buffer whole traces; all spans of a trace must reach the same instance; the app must export everything |
| Rate-limited | Per second | Predictable cost | Biased towards low-traffic periods |

Typical production answer: parent-based sampling in services, export everything to a collector
gateway, tail sampling there (errors, latency > 1 s, business-interesting outcomes such as
rejections, plus a few percent baseline).

### The Observation API

One instrumentation call, many outputs: `Observation.createNotStarted(name, registry).observe(...)`
produces a Timer (with an `error` tag), a LongTaskTimer, a span, and MDC correlation, via handlers
registered on the `ObservationRegistry`.

- `lowCardinalityKeyValue` -> metric tag **and** span attribute (bounded values only).
- `highCardinalityKeyValue` -> span attribute **only** (ids are fine here).
- `@Observed` is the declarative version: needs `management.observations.annotations.enabled=true`
  and AOP on the classpath; proxy-based, so it does not apply to self-invocation.
- `ObservationPredicate` to drop observations (probes), `ObservationFilter` to add/modify key values
  globally, `management.observations.key-values.*` for common keys.

See [`PlaceOrderService.java`](snippets/order-service/src/main/java/com/acme/invest/order/application/PlaceOrderService.java)
(programmatic) and [`PricingClient.java`](snippets/order-service/src/main/java/com/acme/invest/order/pricing/PricingClient.java) (`@Observed`).

---

## 9. Health probes and graceful shutdown

### Liveness vs readiness vs startup

| Probe | Question | On failure | Include | Never include |
|---|---|---|---|---|
| **Startup** | "Has the app finished starting?" | Keep waiting until threshold, then restart | Same endpoint as liveness, generous `failureThreshold` | Anything that makes slow starts look dead |
| **Liveness** | "Is this process broken beyond self-repair?" (deadlock, wedged event loop) | Container restarted | `livenessState` only (process-local) | DB, Kafka, downstream services, caches: a shared outage would restart **every** pod at once and turn a degradation into an outage |
| **Readiness** | "Should this instance receive traffic **right now**?" | Removed from Service / target group, not restarted | `readinessState`, plus per-instance prerequisites that every request needs (e.g. its own DB pool) | Shared dependencies whose failure the app handles with fallbacks; slow checks |

Spring Boot specifics (3.x):

- Probe groups at `/actuator/health/liveness` and `/actuator/health/readiness`, auto-enabled on
  Kubernetes, or with `management.endpoint.health.probes.enabled=true`.
  `management.endpoint.health.probes.add-additional-paths=true` also serves `/livez` and `/readyz`
  on the main port.
- Add indicators with `management.endpoint.health.group.readiness.include=readinessState,db`.
- Boot manages `LivenessState` / `ReadinessState` through the application lifecycle; your code can
  publish `AvailabilityChangeEvent` (e.g. `ReadinessState.REFUSING_TRAFFIC` while warming a cache).
- Keep health checks cheap and non-blocking: [`OutboxHealthIndicator`](snippets/order-service/src/main/java/com/acme/invest/order/outbox/OutboxHealthIndicator.java)
  reads a cached snapshot and is deliberately in a separate `dependencies` group, NOT in liveness or
  readiness (the backlog is shared by all instances).

**Kafka consumers and readiness:** readiness only controls HTTP traffic routing. A pod that is
"not ready" keeps consuming from Kafka. If a consumer must stop when a dependency is down, pause
the listener containers (`KafkaListenerEndpointRegistry` -> `pause()`), or rely on the error
handler's back-off.

**ECS instead of EKS:** there is no liveness/readiness split. The ALB target group health check
plays the readiness role (point it at `/readyz`), and the optional ECS container health check plays
the liveness role (point it at `/livez`).

### Graceful shutdown

```mermaid
sequenceDiagram
    participant K8s as Kubernetes
    participant LB as Service / ALB target group
    participant App as order-service JVM
    K8s->>LB: endpoint removed (async, takes seconds)
    K8s->>App: preStop hook: sleep 10s
    Note over App: still serving: LB may still route here
    K8s->>App: SIGTERM
    App->>App: ReadinessState = REFUSING_TRAFFIC
    App->>App: web server stops accepting, drains in-flight requests
    App->>App: Kafka listener containers stop, commit offsets of processed records
    App->>App: outbox relay and schedulers stop, context closes
    Note over App,K8s: must finish before terminationGracePeriodSeconds, or SIGKILL
```

- Graceful shutdown of the embedded server is **on by default since Boot 3.4**
  (`server.shutdown=immediate` disables it); bound each phase with
  `spring.lifecycle.timeout-per-shutdown-phase`.
- The `preStop` sleep covers the race between endpoint removal and SIGTERM; without it, clients see
  connection resets on every deploy.
- `terminationGracePeriodSeconds` > preStop + shutdown phases + margin.
- For Kafka, a clean stop commits offsets and leaves the group, which shortens the rebalance;
  idempotent consumers make the unavoidable redeliveries harmless.
- Deployment excerpt: [`order-service-deployment.yaml`](snippets/k8s/order-service-deployment.yaml).

---

## 10. Alerting and dashboards

### Symptom-based vs cause-based

| | Symptom-based | Cause-based |
|---|---|---|
| Examples | SLO burn rate, fills late, canary failing, orders/min dropped to 0 | CPU 90%, pool pending > 0, GC pressure, one pod restarted |
| Pros | Directly tied to user pain; few alerts cover many causes | Points to the fix; can predict problems |
| Cons | Says little about why | Many false positives (high CPU with no user impact); misses causes you did not list |
| Use | **Page** | Ticket, dashboard, or annotation on the symptom alert |

Exception: page on a cause when it predicts imminent, certain user impact and there is time to act
(disk 95% and growing on a broker, certificate expiring in 3 days).

### Anatomy of a good alert

- **Actionable**: someone must do something now; otherwise it is a ticket or a dashboard.
- **Urgent** enough to page, or routed to a ticket queue.
- **Runbook link**, dashboard link, owning team, clear summary with the current value.
- **Hysteresis**: `for:` duration or N-of-M datapoints, so it does not flap.
- **Tested**: alert rules are code (reviewed, unit-tested with `promtool test rules`, deployed by CI).

Alerts used here: [`acme-invest-alerts.yaml`](snippets/observability/prometheus/acme-invest-alerts.yaml)
(burn rates, error rate, p99, stuck partition, growing lag, dead-letters, outbox age, cause alerts)
and [`cloudwatch-alarms.tf`](snippets/infra/terraform/cloudwatch-alarms.tf) (ALB 5xx ratio with
metric math, p99, MSK time lag, Aurora connections, composite alarm).

### Severity levels

| Severity | Route | Examples |
|---|---|---|
| page (SEV1/2 candidate) | Pager, 24/7 | Fast/slow SLO burn, fills stuck, outbox stuck, records dead-lettered on fills |
| ticket | Team queue, business hours | Slow budget leak, lag slowly growing, pool saturation, GC pressure, scrape target down |
| info | Dashboard / chat only | Deploy markers, autoscaling events |

### Alert fatigue

Symptoms: pages acknowledged and ignored, "it always fires at market open", silences that never
expire. Fixes: delete alerts nobody acts on, move cause alerts to tickets, group related alerts
(composite alarms, Alertmanager grouping by service), tune thresholds with data, inhibit
downstream alerts when an upstream one fires (if the DB is down, do not also page for each
service). Measure: pages per week per on-call, percentage actionable.

### Dashboard layout

Top-down, from "are users OK?" to "why?", the same layout for every service (one template with an
`application` variable): [`service-overview.dashboard.json`](snippets/observability/grafana/service-overview.dashboard.json).

1. **Service overview (SLOs + RED):** error budget consumed, burn rate, request rate by endpoint,
   5xx ratio, latency p50/p95/p99, 4xx by status.
2. **Business:** orders placed vs rejected (by reason), time-to-fill, saga failures.
3. **Async pipeline:** lag per partition (broker side), record age at processing, outbox pending
   and oldest age, dead-lettered records, listener processing time.
4. **Dependencies:** Hikari active/idle/pending, acquire time and timeouts, outbound HTTP latency
   and errors per client.
5. **Runtime:** heap, GC pause share, CPU and threads (and container throttling).

Plus deploy annotations on every time series panel: half of all incidents start with a deploy.

### Synthetic monitoring

A canary (CloudWatch Synthetics or similar) runs every minute from outside: logs in a test account,
requests a quote, places a LIMIT order far from the market on a sandbox instrument, checks it
appears, cancels it. It detects "everything is green but users cannot trade" (DNS, certificates,
auth provider, WAF rules), and provides traffic when real traffic is too low for SLO math.

### Incident response

Process, severity policy, roles and two worked incidents (consumer lag after a poison message;
DB connection pool exhaustion), with a table of which signal revealed what:
[incident-response.md](incident-response.md). Templates: [runbook](runbooks/order-service-consumer-lag.md),
[postmortem](runbooks/postmortem-template.md).

---

## 11. Spring Boot 4: what changes

Spring Boot 4.0 (November 2025) keeps the same concepts; the main differences for this chapter:

- New `spring-boot-starter-opentelemetry`: brings the OpenTelemetry API/SDK auto-configuration,
  the Micrometer OTel tracing bridge and the OTLP metrics registry, to export metrics and traces
  over OTLP.
- OTLP export properties moved under `management.opentelemetry.*` (e.g. traces:
  `management.opentelemetry.tracing.export.otlp.endpoint`, logs:
  `management.opentelemetry.logging.export.otlp.endpoint`); `management.tracing.enabled` became
  `management.tracing.export.enabled`.
- Modularised auto-configuration and moved packages (e.g. the health contributor API). Check the
  migration guide before copying 3.x imports.
- Micrometer 1.16 / Micrometer Tracing 1.6 generation; `@MeterTag` on `@Counted`/`@Timed`.

Interview angle: "the protocol that matters is OTLP; Micrometer stays the instrumentation API,
the export path is configuration".

---

## 12. Snippet index

| File | Shows |
|---|---|
| [`application.yml`](snippets/order-service/src/main/resources/application.yml) | Actuator exposure, probes, health groups, histograms/SLO buckets, common tags, tracing + OTLP, Kafka observation, structured logging, graceful shutdown |
| [`OrderMetrics.java`](snippets/order-service/src/main/java/com/acme/invest/order/observability/OrderMetrics.java) | Counter, Timer with histogram + SLO buckets, DistributionSummary, MeterProvider for dynamic tags |
| [`OutboxMonitor.java`](snippets/order-service/src/main/java/com/acme/invest/order/outbox/OutboxMonitor.java) | Gauges fed by a scheduled snapshot (weak reference trap, scrape cost) |
| [`OutboxHealthIndicator.java`](snippets/order-service/src/main/java/com/acme/invest/order/outbox/OutboxHealthIndicator.java) | Custom HealthIndicator with custom status, stale-data handling |
| [`PlaceOrderService.java`](snippets/order-service/src/main/java/com/acme/invest/order/application/PlaceOrderService.java) | Observation API, low vs high cardinality key values, fluent structured logging |
| [`PricingClient.java`](snippets/order-service/src/main/java/com/acme/invest/order/pricing/PricingClient.java) | `@Observed`, instrumented `RestClient`, URI templates |
| [`ObservabilityConfig.java`](snippets/order-service/src/main/java/com/acme/invest/order/observability/ObservabilityConfig.java) | Context propagation for async, cardinality MeterFilters, ObservationPredicate |
| [`KafkaErrorHandlingConfig.java`](snippets/order-service/src/main/java/com/acme/invest/order/observability/KafkaErrorHandlingConfig.java) | Bounded retries + DLT, retry listener metrics/logs |
| [`CorrelationId*.java`](snippets/order-service/src/main/java/com/acme/invest/common/correlation/) | MDC filter, Kafka producer interceptor, record interceptor with record-age metric |
| [`acme-invest-recording-rules.yaml`](snippets/observability/prometheus/acme-invest-recording-rules.yaml) / [`acme-invest-alerts.yaml`](snippets/observability/prometheus/acme-invest-alerts.yaml) | SLI recording rules; burn-rate, latency, lag, outbox, DLT, cause alerts |
| [`cloudwatch-alarms.tf`](snippets/infra/terraform/cloudwatch-alarms.tf) | CloudWatch alarms with metric math, percentiles, MSK lag, composite alarm |
| [`service-overview.dashboard.json`](snippets/observability/grafana/service-overview.dashboard.json) | Grafana dashboard in five rows |
| [`collector-config.yaml`](snippets/observability/otel-collector/collector-config.yaml) | OTel/ADOT collector: scrape, redact, tail sampling, X-Ray + AMP export |
| [`order-service-deployment.yaml`](snippets/k8s/order-service-deployment.yaml) | Startup/liveness/readiness probes, preStop, grace period, collector sidecar |
| [`logs-insights-queries.md`](snippets/observability/cloudwatch/logs-insights-queries.md) | Eight Logs Insights queries for triage, poison messages, cost and leak checks |
| [`order-service-consumer-lag.md`](runbooks/order-service-consumer-lag.md) | Runbook |
| [`postmortem-template.md`](runbooks/postmortem-template.md) | Blameless postmortem template |
| [`BurnRateTable.java`](tools/BurnRateTable.java) | Runnable derivation of burn-rate thresholds |

The PromQL in the rule files and dashboard was syntax-checked with a PromQL parser; the Java
snippets target Spring Boot 3.5 APIs but were not compiled here (no dependency download available),
except `BurnRateTable.java`, which runs on a plain JDK 21.

---

## 13. Common mistakes / red flags

- Paging on CPU, memory or a single pod restart; no alert at all on user-facing symptoms.
- Only HTTP SLOs on an event-driven system: Kafka pipelines fail silently while the API is green.
- Alerting on **summed** lag across partitions: one stuck partition hides behind eleven healthy ones.
- Relying only on client-side lag metrics: they vanish when the consumer dies.
- Latency metrics as the only freshness signal (survivorship bias: stuck work is never measured).
- `orderId`, `accountId`, raw URIs or exception messages as metric tags.
- Averaging client-side percentiles across pods; alerting on average latency.
- Gauges that query the DB on every scrape; gauges on objects that get garbage collected (NaN).
- DB, Kafka or downstream checks in **liveness**; shared dependencies in **readiness** without fallbacks.
- No `preStop`/grace period: errors on every deploy that people learn to ignore.
- Unbounded Kafka retries without a DLT: one poison message blocks a partition forever.
- Logging tokens, PII or whole request bodies; using logs as the audit trail.
- `ERROR` for expected business outcomes; logging and rethrowing at every layer.
- New `Thread`/`CompletableFuture` on the common pool, losing trace context and MDC; MDC not cleared
  in `finally` on pooled threads.
- Outbox relay publishing without stored correlation id / traceparent: traces break at the outbox.
- Tail sampling configured in the collector while the app head-samples at 10%.
- Alerts without runbooks, silences without expiry, dashboards nobody opens.
- Actuator `env`/`heapdump` exposed on the public port.

---

## 14. Interview questions

1. **What is the difference between monitoring and observability?**
   Monitoring checks known failure modes with predefined metrics and alerts. Observability is the
   ability to answer new questions about the system's state from its telemetry, which requires
   rich, correlated, high-dimensional data (traces, structured logs). Monitoring is built on top of
   observable telemetry; you need both.

2. **RED vs USE vs golden signals: when do you use which?**
   RED for anything that handles requests or messages (rate, errors, duration); USE for resources
   (utilisation, saturation, errors of pools, CPUs, queues). Golden signals = RED + saturation for a
   user-facing service. RED says which service hurts, USE says which resource causes it.

3. **How would you define SLOs for an order placement flow?**
   Availability (non-5xx share of valid `POST /orders` over 30 days, e.g. 99.9%), latency as a ratio
   (99% under 300 ms), and for the async part a freshness SLO (99% of fills applied within 5 s).
   Measure near the user, exclude client errors, agree an error budget policy with product.

4. **Explain burn-rate alerting and why multiple windows.**
   Burn rate is error ratio divided by budget ratio. Page when, e.g., 2% of the monthly budget burns
   in 1 hour (burn 14.4) or 5% in 6 hours (burn 6); ticket for 10% in 3 days. The long window gives
   significance, the short one (1/12 of it) confirms it is still happening, so alerts reset quickly.
   This avoids both paging on blips and missing slow leaks.

5. **Percentiles vs histograms in Micrometer?**
   Client-side percentiles are computed per instance and cannot be aggregated. Histograms export
   buckets that the backend aggregates across instances and slices with `histogram_quantile`. Add
   SLO buckets at the thresholds you alert on; enable histograms selectively because each bucket is
   a series.

6. **What is cardinality and how do you control it?**
   Number of unique series = product of tag values. Use only bounded tag values (enums, URI
   templates), put ids in spans and logs, cap tags with `MeterFilter.maximumAllowableTags`, use
   exemplars to link metrics to traces, and review new metrics in code review.

7. **How do you propagate a trace through Kafka?**
   Enable observation on `KafkaTemplate` and listener containers: the producer writes W3C
   `traceparent` into record headers, the consumer extracts it and continues the trace. With an
   outbox, store the traceparent and correlation id in the outbox row and have the relay set the
   headers, because the relay thread has no request context.

8. **Trace id vs correlation id?**
   The trace id is created by the tracer, may be unsampled and breaks where context is not
   propagated. A correlation id is a business identifier we control, stored with the order and
   carried in headers and outbox rows, so it always finds every log line of a flow.

9. **Head vs tail sampling?**
   Head sampling decides at the root (cheap, consistent, but drops most errors). Tail sampling
   decides after the trace completes in a collector (keeps all errors and slow traces) at the cost
   of buffering and routing all spans of a trace to one collector, and the app must export everything.

10. **What goes in liveness and readiness probes?**
    Liveness: only process-local state; a dependency in liveness makes a shared outage restart all
    pods. Readiness: whether this instance should get traffic now, including per-instance
    prerequisites; shared dependencies only if there is no fallback. Startup probe for slow starts.
    Readiness does not stop Kafka consumption.

11. **How do you do graceful shutdown on Kubernetes?**
    preStop sleep so load balancers stop routing first; on SIGTERM Spring marks readiness refusing,
    the server drains in-flight requests (default since Boot 3.4), Kafka containers stop and commit;
    `timeout-per-shutdown-phase` bounds it and `terminationGracePeriodSeconds` must exceed the total.

12. **How do you monitor Kafka consumers?**
    Broker-side lag per partition (survives consumer death), offset progress (stuck detection), time
    lag / record age for freshness, rebalance count, listener processing time, DLT rate. Alert on
    "lag > 0 and offset not moving" per partition and on time lag, not on summed offset lag.

13. **How would you monitor a transactional outbox?**
    Pending count and, more importantly, the age of the oldest unpublished event, from a cheap
    periodic query on a partial index, exposed as gauges; alert on age; health detail in a
    non-probe group.

14. **Symptom-based vs cause-based alerts?**
    Page on symptoms users feel (SLO burn, freshness, canary); causes go to tickets and dashboards
    for diagnosis, unless they predict certain, imminent impact. Every page needs a runbook and an action.

15. **What should never be in logs?**
    Secrets, tokens, credentials, PII (names, emails, addresses, IBANs, national ids), whole request
    bodies. Use pseudonymous ids, redact in the collector, audit with queries, rotate anything leaked.

16. **Walk me through an incident where consumer lag grows.**
    Check whether it is one partition (poison message: frozen offset, same offset failing in logs)
    or all (capacity/dependency: look at processing time, DB pool, downstream latency). Mitigate:
    rollback, dead-letter the record, skip offset as last resort with a record for replay. Then fix,
    replay, reconcile, and postmortem (bounded retries + DLT, stuck-partition alert, contract tests).

17. **The HTTP API is green but customers say orders are stuck. What do you look at?**
    The async pipeline: broker-side lag per partition, outbox oldest age, DLT counters, a
    reconciliation metric of pending orders older than N minutes. Latency histograms can look normal
    because stuck work is never measured.

18. **X-Ray vs OpenTelemetry on AWS?**
    OTel is the instrumentation and propagation standard; X-Ray is one backend. AWS put the X-Ray SDKs
    and daemon on a path to end of support and recommends OTel (ADOT or upstream) sending to X-Ray or
    CloudWatch. Use W3C propagation between services and bridge X-Ray headers at AWS-managed edges.

19. **What does the Observation API give you over plain Micrometer timers?**
    One instrumentation point producing a timer, a long-task timer, a span and log correlation,
    with low-cardinality values as tags and high-cardinality ones only on the span; handlers decide
    the outputs, so adding tracing later needs no code change.

---

## 15. Explain it in 60 seconds

"For Spring Boot services on AWS I start from what the customer feels. For Acme Invest that is
placing an order and seeing it filled, so I define SLOs for order placement availability and
latency, and a freshness SLO for fills, and I page on error-budget burn rate with a short and a
long window, not on CPU. Micrometer and the Observation API give me timers with histograms,
business counters and spans from one place; I keep tags low-cardinality and put ids on spans and in
JSON logs. Traces propagate with W3C traceparent over HTTP and Kafka headers, and I store the trace
and correlation ids in the outbox so the flow does not break there. Because HTTP metrics are blind
to Kafka, I watch broker-side lag per partition and the age of the oldest outbox event. Liveness
only checks the process, readiness what the instance needs, and shutdown drains gracefully. Apps
send OTLP and Prometheus metrics to a local ADOT collector, which feeds Managed Prometheus, X-Ray
and CloudWatch, with Grafana on top. When something breaks I mitigate first, then diagnose top-down
from the service dashboard to dependencies to the JVM, and finish with a blameless postmortem whose
action items change the system."
