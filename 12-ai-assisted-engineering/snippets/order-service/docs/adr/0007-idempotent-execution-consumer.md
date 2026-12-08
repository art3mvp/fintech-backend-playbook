---
status: accepted
date: 2026-10-14
deciders: order team, portfolio team, platform architect
supersedes: none
---

# ADR 0007: Idempotent consumption of `executions.v1` with an inbox table

## Context

`executions.v1` is delivered at least once. In October 2026 a consumer-group rebalance caused
some fills to be applied twice in portfolio-service (see postmortem 2026-10-position-double-apply).
Exactly-once semantics in Kafka cover Kafka-to-Kafka flows; our side effect is a database write,
so Kafka transactions alone do not prevent duplicates.

## Decision

Every consumer of `executions.v1` records `(consumer, executionId)` in `processed_events` in the
same database transaction as its side effect, using `INSERT ... ON CONFLICT DO NOTHING`. If no row
is inserted, the event was already processed and the consumer returns. Side effects use atomic
SQL (upsert / conditional update). Failures propagate to the container error handler (retry with
backoff, then `executions.v1.dlt`).

## Consequences

- Positive: duplicates are harmless; replays from an earlier offset are safe; simple to test.
- Negative: one extra insert per event; `processed_events` must be purged (retention longer than
  topic retention plus the longest replay window we allow).
- The idempotency key depends on execution-service guaranteeing a unique `executionId` per fill;
  this is part of the `executions.v1` contract in `docs/api/asyncapi.yaml`.

## Alternatives considered

- Per-position last-applied sequence number: no extra table, but needs strictly ordered,
  gap-free sequences per key from execution-service. Rejected for now.
- Relying on Kafka exactly-once: does not cover the database side effect.
