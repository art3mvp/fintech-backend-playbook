# Pull request description template

> Goal: a reviewer understands **why**, **what** and **how to verify** in under two minutes. Keep PRs small;
> if the description needs many sections, the PR is probably too big.

```markdown
## Why
<Problem or ticket link, one or two sentences. What changes for users or operators.>

## What
- <Main change 1>
- <Main change 2>
- Out of scope / follow-ups: <link>

## How to review
<Suggested reading order, the file where the important logic lives, anything generated or mechanical
that can be skimmed.>

## Risk and rollout
- Behind flag: `<flag-name>` (default OFF) | not flagged because <reason>
- Backward compatible: API / events / schema? <yes/no + notes>
- Migration: <none | additive | details>
- Rollback: <flag off | revert | special steps>

## Testing
- <Unit / integration / contract tests added>
- <Manual verification steps and results>

## Observability
- <New metrics, logs, alerts, dashboard changes; runbook updated?>

## AI assistance (if used)
- <What was generated or assisted; confirm it was reviewed, understood and tested by the author.>

## Checklist
- [ ] Tests cover the new behaviour and the failure paths
- [ ] No secrets or personal data in code, logs or test fixtures
- [ ] Docs / ADR / API spec updated if needed
```

## Filled example (illustrative)

```markdown
## Why
Recurring plan executions must never create two orders for the same plan and business date, even if the
daily trigger is retried (RFC-031, ADR-0012). Part of slice 1.

## What
- New table `plan_execution` with unique (plan_id, business_date); Flyway migration, additive only.
- `RecurringPlanService.execute` claims the execution row first: COMPLETED -> no-op; PENDING (earlier crash) -> resume safely.
- Cash reservation and order creation use `planId:businessDate` as idempotency key.
- Out of scope: insufficient-cash notification (next PR).

## How to review
Start with `RecurringPlanService.execute`. The migration and the repository are mechanical.

## Risk and rollout
- Behind flag `recurring-investments.enabled` (default OFF).
- Backward compatible: yes, no existing table or event changed.
- Rollback: flag off; the new table can stay.

## Testing
- Integration test with Testcontainers (PostgreSQL): executing the same date twice creates one order;
  a crash simulated after the claim is resumed on retry.
- Unit tests for the duplicate-key path.

## Observability
- Counter `recurring_plan_executions_total{status}`; duplicate attempts visible as status="DUPLICATE_SKIPPED".
- Runbook: added "re-run business date" entry.
```
