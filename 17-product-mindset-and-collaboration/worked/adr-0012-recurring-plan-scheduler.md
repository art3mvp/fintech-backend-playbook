# ADR-0012: Trigger recurring plan executions with one daily scheduled job and a database idempotency key

> Filled example of [templates/adr.md](../templates/adr.md). Context: [RFC-031](recurring-investments-rfc.md). Illustrative.

- **Status**: Accepted
- **Date**: (week 2)
- **Deciders**: Orders team; reviewed by Platform team
- **Supersedes / superseded by**: none

## Context

Recurring plans (RFC-031) must execute exactly once per plan per business date. `order-service` runs
several instances. Plan volume in the first year is expected to be in the tens of thousands per day, all
due on predictable days. We need: no duplicate executions under retries or multiple instances; ability to
re-run a business date after an outage; visibility for Operations.

## Options

1. **In-process scheduler annotation on every instance** (e.g. a cron-style method). Simple, but every
   instance fires; needs a distributed lock (e.g. a lock-table library) to avoid parallel runs, and
   re-running a date is manual.
2. **External managed scheduler triggers one job per business date** (e.g. a cloud scheduler calling an
   internal endpoint or putting a message on a queue). One trigger, visible, retryable; adds an
   infrastructure dependency.
3. **One delayed message per plan execution** scheduled at plan creation. Fine-grained but hard to
   change when the plan is edited, and many in-flight timers to reason about.

## Decision

Option 2: a managed scheduler emits one "run business date D" trigger per day. The handler pages through
due plans and processes each one independently. **Correctness does not depend on the scheduler firing
once**: every execution first claims `plan_execution(planId, businessDate)` (status PENDING) under a
unique constraint. A later attempt that finds the row COMPLETED is a no-op; one that finds it still PENDING
(an earlier attempt crashed midway) resumes the work, which is safe because every downstream call uses
`planId:businessDate` as the idempotency key. Treating PENDING as "done" would silently skip a customer's
investment, so we explicitly do not.

## Consequences

- Positive: exactly-once *effect* even with at-least-once triggering; a date can be safely re-run by
  Operations from the runbook; one place to monitor ("did date D complete?").
- Negative: dependency on the scheduler infrastructure; we must alert if the trigger does not arrive.
- Neutral: if per-plan timing becomes important (e.g. execution at a customer-chosen hour), revisit option 3.
- Follow-ups: runbook entry "re-run business date"; alert "date D incomplete by cutoff"; reconciliation job.
