# RFC-031: Recurring investment plans (MVP)

> Filled example of [templates/rfc-technical-proposal.md](../templates/rfc-technical-proposal.md).
> Context: [working-with-product.md, section 7](../working-with-product.md#7-worked-example-product-wants-recurring-investments-by-next-quarter).
> All names, numbers and dates are illustrative.

| | |
|---|---|
| **Status** | In review |
| **Author** | (engineer on the Orders team) |
| **Reviewers** | Orders team, Portfolio team, Execution team, Product owner (Investing), Operations lead, Compliance contact |
| **Decision needed by** | Friday of week 2 (so slice 1 can start in week 3) |
| **Decision makers** | Product owner (scope), Orders tech lead (design) |

## 1. Summary (what we want you to decide)

We propose to build recurring investment plans inside `order-service`: a customer chooses an ETF, a fixed
EUR amount and a monthly day; on that business day we reserve cash, create a normal market order with a
deterministic idempotency key and notify the customer. MVP covers **monthly, EUR, top fractional-enabled
ETFs, funded from the cash balance**, released gradually behind a flag. We ask reviewers to agree the
scope, the non-goals and the design choice in section 5.

## 2. Problem and goals

Customers who invest regularly must place each order by hand. Some forget, some move regular savings to
competitors that automate it.

**Goals**
- Customers can create, pause, edit and cancel a monthly plan for an eligible ETF.
- Plans execute reliably on the right business day, exactly once.
- Customers and support can see what happened to every execution.

**Success metrics** (reviewed 30 and 90 days after 100% rollout)
- % of eligible customers with an active plan (target agreed with Product).
- Monthly volume invested through plans.
- Plan retention after 3 executions.

**Guardrails**
- 0 duplicate executions; 0 silent missed executions (every miss produces a customer notification).
- Failed/skipped execution rate, tracked by reason.
- Support contacts per 1,000 executions.
- No regression in p99 latency for manual orders at market open.

## 3. Non-goals (this increment)

- Weekly/bi-weekly frequencies, non-EUR instruments and FX conversion.
- Direct-debit funding from an external bank account.
- Block (aggregated) orders across customers.
- Stocks and non-fractional instruments.

## 4. Proposed design

```mermaid
flowchart LR
  UI[App] -->|REST: POST /recurring-plans| OS[order-service<br/>RecurringPlan aggregate]
  SCH[Daily scheduler trigger] --> OS
  OS -->|reserve cash, idempotent| PS[portfolio-service]
  OS -->|orders.v1| ES[execution-service]
  ES -->|executions.v1| OS
  OS -->|plan events| NS[notification-service]
  OS --> DB[(plans + plan_executions<br/>unique planId+businessDate)]
```

- **Data**: `recurring_plan(planId, accountId, isin, amount, currency, dayOfMonth, status ACTIVE|PAUSED|CANCELLED, version)`,
  `plan_execution(planId, businessDate, status, orderId, reason)` with a **unique constraint on (planId, businessDate)**.
- **Scheduling**: one daily trigger per business date; the job pages through due plans and processes
  each execution independently. Execution day on a non-trading day moves to the next trading day using the
  trading calendar.
- **Idempotency**: the execution row is claimed first (unique key, status PENDING); cash reservation and order
  creation use `planId:businessDate` as the idempotency key / client order id. A retry that finds a PENDING row
  resumes (safe, downstream is idempotent); one that finds it COMPLETED does nothing.
- **Insufficient cash**: execution marked `SKIPPED_INSUFFICIENT_CASH`, customer notified, no retry in MVP.
- **Load**: executions spread across a window after market open, rate-limited, so manual orders keep priority.
- **Concurrency with edits**: plan edits use optimistic locking; an execution already created for date D
  is not affected by an edit on D.
- **Release**: flag `recurring-investments.enabled` evaluated once in the plan-creation and execution paths;
  off by default.

## 5. Options considered

| Option | Pros | Cons | Verdict |
|---|---|---|---|
| **A. Inside order-service (proposed)** | Reuses order lifecycle, idempotency and audit; fastest | order-service grows; scheduler is a new responsibility | Chosen for MVP; revisit if plans get complex |
| B. New `recurring-plan-service` emitting order commands | Clear boundary, independent scaling | New service to run; distributed idempotency across two services; slower to MVP | Good candidate once block orders / direct debit arrive |
| C. Vendor savings-plan module | Possibly fast | Contract, due diligence, lock-in; integration with our order flow unclear | Not now |
| D. Do nothing | No cost | Competitive gap persists; roadmap commitment missed | Rejected |

Scheduling mechanism choice is recorded in [ADR-0012](adr-0012-recurring-plan-scheduler.md).

## 6. Risks and mitigations

| Risk | Mitigation |
|---|---|
| Duplicate execution | Unique (planId, businessDate), idempotent downstream calls, daily reconciliation of plan executions vs orders |
| Fractional support narrower than assumed | 3-day spike in week 1; instrument allowlist |
| Load at market open | Execution window + rate limit; load test with 10x expected plans |
| Compliance timing | Disclosure copy reviewed from week 1; launch gated on sign-off |
| Support load from skips | Clear notification copy, support FAQ, plan history in back-office view |

## 7. Observability

- Metrics: plans created/paused/cancelled; executions by status and reason; time from scheduled to filled;
  duplicate-key rejections (should be low, non-zero means retries are happening).
- Alert: executions for business date D not completed by a set time; skip rate above threshold; any reconciliation break.
- Dashboard: business and technical panels side by side, shared with Product and Operations.

## 8. Rollout and rollback

1. Internal staff (2 weeks, real money, small amounts).
2. 5% of eligible customers → 25% → 100%, one step per week if guardrails are green.
3. **Rollback**: flag off stops new plans and new executions; existing plans remain stored and are paused
   with a customer notification. No data migration to undo (schema changes are additive).

## 9. Estimate

9-12 weeks including rollout, ~75% confidence; refined after the spike. Main drivers of the upper end:
fractional support and compliance timing.

## 10. Open questions

| Question | Owner | Due |
|---|---|---|
| Final instrument allowlist | Product owner + Execution team | Week 2 |
| Disclosure wording and where it is shown | Compliance | Week 4 |
| Can support cancel a plan on behalf of a customer? Audit needs? | Operations lead | Week 3 |
| Retention of plan history | Compliance / Data | Week 4 |

## 11. Decision log

| Date | Decision | By |
|---|---|---|
| (week 2) | Scope and non-goals as in sections 2-3 | Product owner |
| (week 2) | Option A, scheduler per ADR-0012 | Orders tech lead |
