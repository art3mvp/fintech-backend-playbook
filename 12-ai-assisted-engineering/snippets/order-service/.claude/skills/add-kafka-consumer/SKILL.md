---
name: add-kafka-consumer
description: >-
  Adds a new idempotent Kafka consumer to an Acme Invest Spring Boot service (inbox table,
  container error handler with DLT, integration test with redelivery). Use when a task asks to
  consume, listen to or react to events from a Kafka topic such as orders.v1, executions.v1,
  positions.v1 or prices.v1.
license: Proprietary - Acme Invest internal
metadata:
  owner: platform-guild
  version: "2.0"
---

# Add an idempotent Kafka consumer

Kafka delivers at least once. Every consumer must give the same result if a record is delivered
twice, and must never lose a record because an exception was swallowed.

## Before writing code, answer (put the answers in your plan)

1. Topic, key, and the event's unique id field (the idempotency key). If the event has no unique
   id, STOP and ask: the producer contract must be fixed first.
2. Does ordering matter? Ordering is only guaranteed per partition, i.e. per key.
3. What is the side effect (DB write, outbound event, external call)? External calls cannot share a
   DB transaction: use the outbox for outbound events.
4. Which exceptions are transient (retry) and which are permanent (straight to DLT)?

## Steps

1. Copy `assets/IdempotentConsumerTemplate.java.txt` to the service's `messaging` package and
   rename. Keep the structure: inbox insert first, `ON CONFLICT DO NOTHING`, early return on 0 rows,
   then the side effect, all in one `@Transactional` method.
2. Consumer group id = `<service-name>`; inbox `consumer` value = `<service>-<topic-without-version>`.
3. No `try/catch` around the side effect. The service's `DefaultErrorHandler` bean retries with
   backoff and publishes to `<topic>.dlt`. Register new permanent exception types as not retryable.
4. Side effects in SQL must be atomic (upsert / conditional update), never read-modify-write.
5. Logging: internal UUIDs, partition and offset only; never the payload.
6. Tests (Testcontainers Kafka + PostgreSQL, `*IT.java`):
   - happy path: event -> expected state;
   - same record delivered twice -> state applied once;
   - transient failure once (e.g. stubbed repository throws) -> eventually applied;
   - poison message -> lands on `<topic>.dlt`, consumer continues with the next record.
7. Add the topic to `docs/api/asyncapi.yaml` (consumed channels) and, if new, a DLT alert and a
   runbook entry for replay.

## Done when

`./mvnw verify` is green with the four tests above, and the PR description states the idempotency
key, the retry/DLT classification and the inbox retention.
