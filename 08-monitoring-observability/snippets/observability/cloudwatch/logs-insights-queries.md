# CloudWatch Logs Insights queries for Acme Invest

Assumptions: services log one JSON object per line using Spring Boot structured logging with the
`ecs` format (`logging.structured.format.console=ecs`). Logs Insights discovers JSON fields
automatically and flattens nested objects into dotted names, so the ECS field `log.level` is
queried as `log.level` whether Spring writes it nested or as a dotted key. MDC entries
(`traceId`, `spanId`, `correlationId`) and SLF4J key-values (`orderId`, `reason`, ...) are top-level
members. Check one real log line first (`fields @message | limit 1`): field names are the
contract these queries depend on.

Log groups follow `/acme-invest/prod/<service>`. Select several log groups at once to follow a
flow across services.

## 1. Error volume per service, 5-minute buckets (first query of any triage)

```
fields @timestamp, service.name, log.level
| filter log.level = "ERROR"
| stats count(*) as errors by service.name, bin(5m)
| sort errors desc
```

## 2. Top error signatures in the last hour (what is actually failing)

Group by exception type and logger, not by message: messages contain ids and would not group.

```
fields error.type, log.logger
| filter log.level = "ERROR"
| stats count(*) as occurrences, earliest(@timestamp) as first_seen, latest(@timestamp) as last_seen
        by error.type, log.logger
| sort occurrences desc
| limit 20
```

## 3. Follow one order end to end (support ticket: "my order is stuck")

Run against order-service, execution-service, portfolio-service and notification-service log groups.

```
fields @timestamp, service.name, log.level, message, traceId, correlationId
| filter orderId = "3f2c9a4e-6a2b-4d8e-9a51-0c6f2b7d1e10" or correlationId = "c7d1e0b2-5f0a-4c3e-8d2a-9b1f6e4a7c33"
| sort @timestamp asc
| limit 200
```

Then pivot: copy the `traceId` into X-Ray / the tracing UI to see timings for the same flow.

## 4. Poison message detection: the same offset failing again and again

From the WARN line logged by the retry listener in `KafkaErrorHandlingConfig`.

```
fields @timestamp, topic, partition, offset, attempt, exception
| filter message = "Kafka record processing failed, will retry"
| stats count(*) as failures, max(attempt) as max_attempt by topic, partition, offset, exception
| sort failures desc
| limit 20
```

One (topic, partition, offset) with hundreds of failures = poison message blocking a partition.

## 5. Rejection reasons (business, not technical errors)

```
fields reason
| filter message = "Order rejected"
| stats count(*) as rejections by reason, bin(15m)
| sort rejections desc
```

A spike in `INSUFFICIENT_FUNDS` right after a deploy of portfolio-service is a bug, not customers.

## 6. Latency from access logs when metrics are missing (backup only)

Metrics are the right tool for latency. This is for when the scrape was broken during the
incident window and you need numbers for the postmortem. Assumes an access-log line with
`http.request.method`, `url.path` and `event.duration` (nanoseconds, per ECS).

```
fields url.path, event.duration / 1000000 as duration_ms
| filter http.request.method = "POST" and url.path = "/orders"
| stats count(*) as requests, pct(duration_ms, 50) as p50, pct(duration_ms, 99) as p99 by bin(5m)
```

## 7. Log volume by logger (cost control: who is flooding CloudWatch?)

```
fields log.logger
| stats count(*) as lines, sum(strlen(@message)) as bytes by service.name, log.logger
| sort bytes desc
| limit 20
```

## 8. Leak check: anything that looks like a secret or PII in logs (run in CI-like audits)

Patterns are illustrative; tune them and treat any hit as an incident (rotate the secret).

```
fields @timestamp, service.name, log.logger
| filter @message like /(?i)bearer\s+[a-z0-9\-_\.]{20,}/
      or @message like /(?i)"password"\s*:/
      or @message like /[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}/
| stats count(*) by service.name, log.logger
```

The third pattern is a rough IBAN shape and will have false positives: the point is to find the
logger, then fix the code.
