# Observability on AWS, and how commercial tools map to the same concepts

Companion to the main [README](README.md). Service features and prices change often: treat
anything here as a map of concepts and check the current AWS docs for limits, prices and regions.

## 1. AWS building blocks

| Need | AWS-native option | Notes for Acme Invest |
|---|---|---|
| Infrastructure metrics (ALB, MSK, Aurora, DynamoDB, Lambda, SQS) | **CloudWatch metrics** (vended automatically) | Free signals from outside the app. Alarms on these still work when the app's telemetry pipeline is down. |
| Application metrics | Micrometer -> Prometheus format -> **Amazon Managed Service for Prometheus (AMP)** via ADOT/collector remote write; or CloudWatch custom metrics (Micrometer CloudWatch registry, CloudWatch agent, or **EMF**) | Custom CloudWatch metrics are billed per metric, and each distinct dimension combination is a separate metric: cardinality is directly money. |
| Dashboards | CloudWatch dashboards; **Amazon Managed Grafana (AMG)** | AMG can query AMP, CloudWatch and X-Ray in one dashboard. |
| Logs | **CloudWatch Logs** (log groups per service, retention per group), Logs Insights for queries, metric filters / subscription filters | Set retention explicitly on every log group: the default is to keep logs forever. |
| Traces | **AWS X-Ray** as backend; instrumentation with **OpenTelemetry** (ADOT or upstream) | AWS announced that the X-Ray SDKs and daemon enter maintenance mode on 2026-02-25 and reach end of support on 2027-02-25, and recommends OpenTelemetry. New code: OTel only. |
| APM-style service view | **CloudWatch Application Signals** (built on OpenTelemetry) | Service map, SLOs, golden signals per operation. Check language/platform support for your runtime. |
| Alerting | **CloudWatch alarms** (static threshold, metric math, anomaly detection, composite alarms) -> SNS -> PagerDuty/Opsgenie/chat; AMP alert manager for Prometheus rules | Composite alarms reduce duplicate pages. |
| Synthetic monitoring | **CloudWatch Synthetics canaries** (scripted HTTP/browser checks on a schedule) | A canary that logs in with a test account and places/cancels a LIMIT order far from the market on a sandbox instrument detects "app is up but cannot trade". |
| Real user monitoring | CloudWatch RUM (web) | Mobile apps usually use a vendor SDK. |
| Collector / agent | **ADOT collector** (AWS-supported OTel Collector distribution), CloudWatch agent | ADOT ships a curated set of components: check that the receivers/processors/exporters you need are included. |

### Embedded Metric Format (EMF)

EMF lets a process emit metrics by writing a specially structured JSON log line; CloudWatch Logs
extracts the metrics asynchronously. It shines where you cannot run a scraper or agent, typically
Lambda:

```json
{
  "_aws": {
    "Timestamp": 1765190400000,
    "CloudWatchMetrics": [{
      "Namespace": "AcmeInvest/Notifications",
      "Dimensions": [["Service", "Channel"]],
      "Metrics": [{ "Name": "NotificationLatency", "Unit": "Milliseconds" }]
    }]
  },
  "Service": "notification-service",
  "Channel": "PUSH",
  "NotificationLatency": 182,
  "orderId": "3f2c9a4e-6a2b-4d8e-9a51-0c6f2b7d1e10"
}
```

Trade-offs to state in an interview:

- Pros: no extra network call, metric and its context live in the same log line (orderId is a
  plain property, NOT a dimension, so it is searchable in Logs Insights without creating a metric
  per order), works in Lambda without a sidecar.
- Cons: you pay for log ingestion AND custom metrics; the spec has hard limits per event (number
  of metric definitions, dimension keys per set, values per array; check the spec page); metric
  arrival is tied to log delivery.
- Libraries exist (AWS EMF library for Java, Powertools for AWS Lambda) so you do not hand-craft JSON.

### Prometheus scrape vs CloudWatch push

| | Prometheus model (pull) | CloudWatch model (push) |
|---|---|---|
| Who sends | Server scrapes `/actuator/prometheus` every N seconds | App (or agent) pushes batches to the API |
| Liveness signal | Free: `up == 0` when scrape fails | Must alarm on missing data (`treat_missing_data`) |
| Short-lived jobs | Awkward (needs Pushgateway or OTLP push) | Natural |
| Query language | PromQL: rates, histograms across instances, joins | Metric math + Metrics Insights: simpler, less expressive |
| Histograms / percentiles | Bucket-based, aggregatable across pods | Percentile statistics on raw values; Micrometer's CloudWatch registry does not ship Prometheus-style bucket histograms |
| Cost driver | Active series in AMP (samples ingested, stored) | Number of custom metrics + API calls |

A common pragmatic split for a Spring Boot + EKS shop: **AWS-vended metrics stay in CloudWatch**
(no choice), **application metrics go to AMP** via the collector, **AMG** shows both, alerts on
application SLOs in AMP alert manager, alarms on managed services in CloudWatch.

On ECS instead of EKS, the same split works with ADOT as a sidecar container; ECS has no
liveness/readiness split (a container health check plus the ALB target group health check, see
the README health section).

### X-Ray vs OpenTelemetry (ADOT)

- X-Ray is a **backend + UI** (service map, trace search). OpenTelemetry is the
  **instrumentation standard** (API, SDK, propagation, OTLP). They are not alternatives anymore:
  you instrument with OTel and choose X-Ray (or another backend) as a destination.
- Propagation: X-Ray historically used its own `X-Amzn-Trace-Id` header. With OTel, use W3C
  `traceparent` between your services; AWS-managed services that inject X-Ray headers (ALB, API
  Gateway, Lambda) can be bridged with the X-Ray propagator. Configure the propagators
  consistently, or traces split at the boundary.
- With Spring Boot you can keep Micrometer Tracing (bridge to OTel) and export OTLP to the ADOT
  collector, or run the OTel Java agent. Do not run both instrumentations on the same spans.

## 2. Commercial tools: same concepts, different packaging

Every product below covers the three pillars, so the interview answer is about the concepts:
"SLO burn alerts, RED per service, traces linked to logs by traceId, cardinality control". Product
details below are high level; check vendor docs for specifics.

| Concept | Grafana stack (OSS / Cloud) | Datadog | Dynatrace | Splunk (Observability Cloud + Platform) | AWS native |
|---|---|---|---|---|---|
| Metrics store | Prometheus / Mimir | Datadog metrics | Dynatrace metrics (Grail) | Splunk Infrastructure Monitoring | CloudWatch, AMP |
| Logs | Loki | Datadog Logs | Dynatrace logs (Grail) | Splunk Platform / Log Observer | CloudWatch Logs |
| Traces | Tempo | Datadog APM | PurePath (OneAgent) | Splunk APM | X-Ray |
| Profiling | Pyroscope | Continuous Profiler | Built into OneAgent | AlwaysOn Profiling | (JFR + your own tooling) |
| Dashboards | Grafana | Dashboards | Dashboards / Notebooks | Dashboards | CloudWatch dashboards, AMG |
| Alerting | Grafana Alerting / Alertmanager | Monitors | Davis AI problems + alerting profiles | Detectors | CloudWatch alarms, AMP alert manager |
| SLOs | Grafana SLO, Sloth, Pyrra | SLOs | SLOs | SLOs | Application Signals SLOs |
| Instrumentation | OTel, Grafana Alloy collector | Datadog agent + tracer, accepts OTLP | OneAgent (auto), accepts OTLP | OTel-based collector and agents | ADOT, CloudWatch agent |
| Synthetic checks | Grafana synthetic monitoring / k6 | Synthetics | Synthetic monitoring | Synthetic monitoring | CloudWatch Synthetics |

How to talk about it:

- **OpenTelemetry is the portability layer.** Instrument once with OTel / Micrometer, send OTLP to
  a collector you control, and the backend becomes a configuration choice. Vendor agents give more
  out of the box (auto-discovery, code-level profiling) at the price of lock-in and per-host or
  per-ingest pricing.
- **Cost model differences matter more than features:** per host (agents), per GB ingested
  (logs), per custom metric / active series (metrics), per indexed span (traces). Cardinality and
  log volume discipline pay off in every product.
- **Correlation is the feature that saves time:** whichever stack, ensure logs carry `traceId`,
  metrics carry exemplars (trace ids on histogram samples), and dashboards link to traces.
