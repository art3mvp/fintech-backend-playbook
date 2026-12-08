# Design 04: Recurring investments (savings plans)

> Prompt: "Clients can set up a savings plan: invest EUR 100 into an ETF every month on the 1st.
> Design the scheduling and execution at scale."

Chosen over the ledger alternative because it exercises more interview themes at once: scheduling at
scale, exactly-once, retries, payment failures, calendars, time zones, and batch execution. The
double-entry ledger appears inside it (allocation booking) and in design 01 (fills).

Code for the core of this design:
[V2__recurring_plans.sql](../snippets/src/main/resources/db/migration/V2__recurring_plans.sql),
[NextRunCalculator.java](../snippets/src/main/java/com/acme/invest/recurring/NextRunCalculator.java),
[RecurringRunMaterializer.java](../snippets/src/main/java/com/acme/invest/recurring/RecurringRunMaterializer.java).

---

## 1. Clarifying questions (and assumed answers)

| Question | Assumed answer |
|----------|----------------|
| Amount or quantity? | Fixed **amount** in account currency (EUR 25 to 10,000); results in fractional shares |
| Frequencies? | Weekly, every two weeks, monthly (day 1-31; 29-31 clamp to month end) |
| Funding? | From cash balance, or by SEPA direct debit pulled from the client's bank before the trade date |
| When is the trade? | In a daily **batch** per venue at a fixed time on the trade date, aggregated across clients |
| Instruments? | ETFs and stocks with fractional support; one instrument per plan (multi-asset plans as evolution) |
| Holidays? | Trade on the next trading day of the instrument's venue |
| What if funding fails? | Retry until the batch cut-off, then skip that period and notify; pause after N consecutive failures |
| Time zones? | The plan date is the client's local date; the trade follows the venue's calendar and time zone |

## 2. Requirements

**Functional**
1. Create, edit, pause, resume, cancel plans; see upcoming and past runs.
2. Exactly one run per plan per period, never two, never silently none.
3. Fund each run (cash reservation or direct debit), then invest in the batch on the trade date.
4. Allocate fractional quantities and costs to each client fairly; book them in the ledger.
5. Notify the client of success or failure; handle payment returns after the fact.

**Non-functional**
- 1 M active plans; strongly clustered dates (the 1st and the 15th).
- Correctness over latency: runs are minutes-to-hours tolerant, but duplicates or misses are incidents.
- Survive restarts/outages: missed schedules are detected and handled by policy, not lost.
- Auditable: every run's inputs (amount, dates, price, allocation) reproducible.

## 3. Estimates

| Quantity | Assumption | Result | So what |
|----------|------------|--------|---------|
| Active plans | | 1 M | small table; the challenge is clustering and correctness, not size |
| Runs on the 1st | 40% of monthly plans on the 1st | **~400 k runs in one batch day** | materialise ahead of time, process with parallel claimers |
| Average day | | ~40 k runs | |
| Materialisation throughput | 500 runs per transaction, ~50-100 ms per batch | ~5-10 k runs/s per instance | 400 k runs in about a minute with one instance; seconds with several |
| Distinct ISINs per batch | popular ETFs dominate | ~2 k ISINs, top 20 = 70% of amount | **one block order per ISIN** instead of 400 k orders |
| Allocation rows | one per run | 400 k ledger journals in the post-trade window | batch inserts, partitioned by ISIN |
| Direct debits | 50% of runs | 200 k collections for the 1st | submitted days before; payment returns arrive days later |

## 4. API

```http
POST   /v1/accounts/{accountId}/recurring-plans         Idempotency-Key   -> 201 plan
GET    /v1/accounts/{accountId}/recurring-plans
PATCH  /v1/accounts/{accountId}/recurring-plans/{planId} If-Match: <version>   (amount, day, instrument)
POST   /v1/accounts/{accountId}/recurring-plans/{planId}:pause | :resume
DELETE /v1/accounts/{accountId}/recurring-plans/{planId}
GET    /v1/accounts/{accountId}/recurring-plans/{planId}/runs?cursor=..
```

```json
{ "isin": "IE00B4L5Y983", "amount": { "amount": "100.00", "currency": "EUR" },
  "frequency": "MONTHLY", "anchorDay": 1, "funding": "DIRECT_DEBIT", "mandateId": "MNDT-...",
  "timeZone": "Europe/Madrid" }
```

Edits apply from the **next not-yet-materialised** period; a run already in flight keeps its snapshot.
The response shows `nextRunDate` and `expectedTradeDate` so the client sees holiday shifts.

## 5. Data model

See [V2__recurring_plans.sql](../snippets/src/main/resources/db/migration/V2__recurring_plans.sql).

- `recurring_plans`: definition + `next_run_date` (local date) + `next_run_at` (instant the scheduler polls) + status + `consecutive_failures`.
- `plan_runs`: one row per (plan, period), **`UNIQUE (plan_id, scheduled_for)`**, with snapshot of amount, `trade_date`, status, attempts, `next_attempt_at`, `order_id`, failure reason. `run_id` is the idempotency key for everything downstream.
- `batches(batch_id PK, venue_mic, isin, trade_date, cutoff_at, status, total_amount, block_order_id)`, `UNIQUE (venue_mic, isin, trade_date, batch_no)`.
- `batch_members(batch_id, run_id) PK, amount` - which runs are in which block.
- `allocations(batch_id, run_id) PK, quantity, avg_price, cost, fee` - the allocation result; unique key = no double allocation.
- Ledger (portfolio-service): journals keyed by `(ALLOCATION, run_id)`.

Run state machine:

```mermaid
stateDiagram-v2
    [*] --> SCHEDULED
    SCHEDULED --> FUNDING: funding started (reserve / direct debit sent)
    FUNDING --> FUNDED: reservation ok / collection credited
    FUNDING --> FUNDING: retry (insufficient cash, until cut-off)
    FUNDING --> FAILED_FUNDING: cut-off passed / debit rejected
    FUNDED --> ORDER_PLACED: included in block order
    ORDER_PLACED --> COMPLETED: allocated
    ORDER_PLACED --> FUNDED: block not (fully) filled -> next batch
    SCHEDULED --> SKIPPED: plan paused/cancelled, or too late (catch-up policy)
    FUNDED --> SKIPPED: plan cancelled before batch (release funds)
    COMPLETED --> [*]
    FAILED_FUNDING --> [*]
    SKIPPED --> [*]
```

## 6. High-level architecture

```mermaid
flowchart LR
    app[App] -->|REST| sp[savings-plan-service]
    sp --- spdb[(Aurora PG<br/>plans, runs, batches,<br/>allocations, outbox)]
    subgraph sp_workers [savings-plan-service workers, N instances]
      mat[materializer<br/>SKIP LOCKED]
      fund[funding worker]
      agg[batch aggregator<br/>per venue cut-off]
      alloc[allocator]
    end
    spdb --- mat
    spdb --- fund
    spdb --- agg
    spdb --- alloc
    fund -->|reserve cash, key=runId| pf[portfolio-service]
    fund -->|collect, key=runId| pay[payments-service<br/>SEPA direct debit]
    agg -->|block order, Idempotency-Key=batchId| os[order-service]
    os --> es[execution-service] --> venue[(venue / executing broker)]
    es --> kex[[executions.v1]]
    kex --> alloc
    alloc -->|allocation journals, key=runId| pf
    spdb -. outbox .-> kev[[savings-plans.v1]]
    kev --> ns[notification-service]
    cal[(trading calendars<br/>payment calendars)] --> sp
```

## 7. Sequence diagrams

### One period from schedule to allocation (cash-funded run)

```mermaid
sequenceDiagram
    autonumber
    participant M as materializer
    participant DB as savings-plan DB
    participant F as funding worker
    participant P as portfolio-service
    participant A as aggregator
    participant O as order-service
    participant X as executions.v1
    participant L as allocator
    M->>DB: claim due plans (FOR UPDATE SKIP LOCKED)
    M->>DB: INSERT run (plan, 2027-03-01) ON CONFLICT DO NOTHING, then advance plan
    F->>DB: pick SCHEDULED runs
    F->>P: reserve 100 EUR (reservationId = runId)
    P-->>F: reserved
    F->>DB: run FUNDED
    Note over A: venue cut-off on trade date
    A->>DB: tx: create batch per ISIN, attach FUNDED runs, runs ORDER_PLACED
    A->>O: POST block order (notional 1.2M EUR, Idempotency-Key = batchId)
    O-->>A: 202 orderId
    X-->>L: fills for block order (avg price 98.4312)
    L->>L: compute allocations pro rata, rounding down, residual to house account
    L->>P: book allocation journals (key = runId)
    L->>DB: allocations + runs COMPLETED + outbox RunCompleted
```

### Direct-debit funded run

```mermaid
sequenceDiagram
    participant F as funding worker
    participant PAY as payments-service
    participant BANK as Client bank (SEPA)
    participant DB as savings-plan DB
    F->>PAY: collect 100 EUR, mandate M, due date D (key = runId)
    PAY->>BANK: SEPA Core direct debit (submitted ahead of D per scheme rules)
    BANK-->>PAY: credited on D (or rejected before D)
    PAY-->>F: CollectionSucceeded(runId) / CollectionFailed(runId, reason)
    F->>DB: run FUNDED / FAILED_FUNDING
    Note over PAY,BANK: A return/refund can still arrive after D: handled as a post-investment debt (8.4)
```

## 8. Deep dives

### 8.1 Exactly-once scheduling without a leader

The usual bad answers are "a cron job on one node" (single point of failure, and on failover two nodes may
run) or "leader election with a distributed lock" (leases expire under pauses; two leaders). The design here
needs neither:

1. **Every instance** runs the materializer every few seconds.
2. It claims due plans with `SELECT ... FOR UPDATE SKIP LOCKED LIMIT 500`: instances partition the work
   without waiting on each other.
3. For each plan, in the **same transaction**: `INSERT plan_runs ... ON CONFLICT (plan_id, scheduled_for) DO NOTHING`
   and advance `next_run_date/next_run_at`.
4. Commit. A crash before commit leaves the plan due -> another tick retries. A crash after commit leaves the run
   created and the plan advanced -> nothing to redo.

The **unique constraint is the correctness guarantee**; `SKIP LOCKED` is only an efficiency and contention
optimisation. Even if two instances somehow processed the same plan (long GC pause, lock timeout), the
second insert is a no-op. This is the general pattern: *make the effect idempotent, then you can afford
at-least-once execution*.

Downstream, the `run_id` is the idempotency key for the cash reservation, the direct debit, and the allocation
journal; the `batch_id` is the Idempotency-Key of the block order. Every external effect has exactly one key.

### 8.2 Time zones, DST, month-end, holidays: two calendars, two questions

- The run's **identity** is the client's local calendar date (`scheduled_for`). Never derive it from an instant
  in UTC: "the 1st" in Madrid starts at 23:00 UTC on the previous day in winter and 22:00 UTC in summer.
- `next_run_at` = local date + local release time + IANA zone -> instant. DST gaps are handled by `java.time`
  (`NextRunCalculator.releaseInstant`).
- **Month-end:** anchor 31 -> 28/29 Feb -> 31 Mar. Compute each month from the *anchor*, not from the previous
  run date, or you drift to the 28th forever.
- **Trade date** = first trading day of the instrument's venue on or after `scheduled_for`. Exchange calendar.
- **Funding date** for direct debit = trade date minus the collection lead time in **payment business days**
  (the SEPA/TARGET calendar), which is a *different* calendar from the exchange's. A day can be an exchange
  holiday but a payment business day, and vice versa.
- Calendars are **versioned reference data**: exchanges publish holidays yearly and occasionally add closures
  (national mourning days). A change must trigger recomputation of `trade_date` for affected, not-yet-ordered runs.

### 8.3 Batching and fair allocation

Why batch: 400 k individual orders at the open would cost more in fees, hit venue rate limits, and give clients
different prices for the same plan on the same day. One block order per ISIN gives every client the **same
average price**, which is also easy to explain for best-execution purposes.

Allocation algorithm for a block with total amount `T`, fills `(q_j, p_j)`, total filled quantity `Q`, average
price `P = sum(q_j x p_j) / Q`:
1. For each run *i* with amount `a_i`: raw quantity `x_i = Q x a_i / T`.
2. Round **down** to the supported precision (e.g. 6 decimals): `x_i' = floor(x_i)`.
3. Cost `c_i = x_i' x P` (+ fee per plan schedule), rounded to cents in the client's favour; the unused cash
   `a_i - c_i` stays in the client's cash balance (released from the reservation).
4. Residual quantity `Q - sum(x_i')` goes to a **house residual account**, reconciled and used in future
   batches. Never let rounding create or destroy shares.
5. Book each allocation as a ledger journal keyed by `(ALLOCATION, run_id)`; the allocations table has PK
   `(batch_id, run_id)`. Re-running the allocator is safe.

Sort order and arithmetic are deterministic (same inputs -> same outputs), so a rerun after a crash produces
identical rows, and auditors can reproduce it.

**Notional block order:** if the executing broker accepts amount-based orders, send `T`. Otherwise buy a
quantity `floor(T / askPrice x (1 - buffer))` and allocate it; the buffer covers price movement and the
unspent cash returns to clients.

**Partial fill of the block** (illiquid ETF): allocate what filled pro rata; unfilled amounts go back to
`FUNDED` for the next batch, or are released at end of day by policy. Tell the client precisely.

### 8.4 Payment failures

- **Insufficient cash** (cash-funded): retry reservation with backoff until the batch cut-off (the client may
  top up), then `FAILED_FUNDING`, notify, `consecutive_failures++`. After N (e.g. 3) consecutive failures,
  pause the plan and tell the client why.
- **Direct debit rejected before the due date** (no mandate, account closed): `FAILED_FUNDING` immediately.
- **Return or refund after investing**: SEPA Core gives the debtor a refund right for authorised collections for
  weeks after the debit (check the current EPC rulebook for exact periods). If we invested on day D and the money
  is pulled back later, the client holds shares that were never paid for. Options to state:
  - Invest only after funds are final: safe, but delays every run by weeks: not acceptable as a product.
  - Invest on credit and treat a return as a **debt**: cash goes negative, sell-side restrictions apply, a
    collections process starts; limit exposure with per-client limits and risk scoring. This is what payment
    systems call "credit risk on unsettled funds", and it is the realistic answer.
- All of this is driven by events from payments-service with `runId` as correlation, processed idempotently.

### 8.5 Retries and the catch-up policy

- Transient errors (timeouts, 5xx from order-service or portfolio-service): retry with exponential backoff and
  jitter using `attempts` and `next_attempt_at`; the same idempotency keys make retries safe.
- **After an outage**, plans whose `next_run_at` is in the past are due. Policy, decided with Product and written
  in an ADR: runs whose trade date can still be met are processed normally; runs that missed their batch by
  more than one trading day are **SKIPPED with a notification** instead of buying days later at a price the
  client did not expect. The materializer drains the backlog in batches (`while processed == BATCH`).
- Poison runs (repeated non-transient failure) -> `FAILED` with reason, out of the retry loop, onto an operations
  dashboard. Never let one bad run block the batch.

### 8.6 The batch cut-off

- Per venue, a cut-off time in the **venue's time zone** (e.g. a fixed time after the open, once liquidity and
  spreads are normal). Runs not FUNDED by then wait for the next batch (next trading day) or fail by policy.
- The aggregator claims the batch creation with a unique key `(venue, isin, trade_date, batch_no)`, so two
  instances cannot create two blocks for the same ISIN.
- Block order submission uses `batch_id` as Idempotency-Key. If order-service is down at cut-off, the
  aggregator retries; if the venue is closed unexpectedly, the order is rejected and the batch moves to the next
  trading day with a notification.

## 9. Failure scenarios

| Failure | What happens | Why it is safe / mitigation |
|---------|--------------|------------------------------|
| Materializer instance dies mid-batch | Transaction rolls back | Plans stay due; another instance claims them |
| Two instances claim the same plan (pathological) | Second insert conflicts | `UNIQUE (plan_id, scheduled_for)` |
| Whole service down on the 1st | No runs created | On recovery the backlog is drained; catch-up policy decides process vs skip |
| DB failover during materialisation | Some transactions fail | Retried on next tick; idempotent |
| portfolio-service timeout on reservation | Unknown outcome | Retry with same `runId` reservation id: idempotent |
| Direct debit returned after investment | Shares unpaid | Debt workflow, negative cash, collections, exposure limits |
| order-service down at cut-off | Block not placed | Retry with `batchId`; move to next trading day after deadline |
| Block partially filled | Some clients not invested | Pro-rata allocation of filled part; rest re-batched or released |
| Allocator crashes mid-way | Some allocations written | Deterministic re-run; PK `(batch_id, run_id)` skips the done ones |
| Wrong holiday calendar | Order on a closed day | Venue rejects; batch rescheduled; calendar fix triggers recomputation |
| App clock skew between instances | Slightly early/late claims | Use DB `now()` in the claim query if exactness matters; correctness unaffected thanks to the unique key |
| Plan edited while run in flight | Ambiguity | Run holds an amount snapshot; edit applies to future periods |

## 10. Trade-offs considered and rejected

| Option | Why rejected / when it would win |
|--------|----------------------------------|
| Single cron node | SPOF; on failover, risk of double runs; no horizontal scale |
| Leader election + distributed lock | Leases expire under pauses (two leaders). If used at all, only for efficiency, with the unique key as the real guard |
| One scheduler entry per plan in a managed scheduler (e.g. a cloud scheduler service) | Viable for moderate counts; but calendar logic (holidays, month-end, funding lead times) lives in our code anyway, quotas need checking, and the "exactly one run per period" guarantee still needs our DB constraint |
| Quartz clustered with JDBC store | Good for hundreds of jobs; 1 M triggers is not what it is designed for; we need business state anyway |
| Database TTL/expiry as a timer | Expiry deletion is best-effort and imprecise (often minutes to days); unsuitable for financial schedules |
| One order per run | Simpler allocation, but 400 k orders at once, more fees, venue limits, different prices for identical plans |
| Kafka delayed topics as scheduler | Kafka has no native per-message delay; building delay on top adds complexity without solving the uniqueness guarantee |

## 11. Evolution

- **Multi-asset plans** ("EUR 300 split 50/30/20 across three ETFs"): a plan produces several runs per period
  (`UNIQUE (plan_id, scheduled_for, leg)`), funding once for the total.
- **Smart timing**: spread batches across the session to reduce market impact for very large blocks.
- **Round-ups / spare change investing**: amounts accumulate from card payments (payments integration) and
  trigger a run when a threshold is reached: event-driven instead of calendar-driven, same run pipeline.
- **New country**: local payment scheme instead of SEPA, different collection lead times and return rules,
  local tax wrappers (plans inside tax-advantaged accounts), local venues and calendars.
- **Ledger service extraction**: allocation journals move to a dedicated double-entry ledger shared with orders
  and payments.

## 12. Two-minute spoken summary

> "A savings plan is a definition; each period becomes a run, and the whole design rests on one rule: one run
> per plan per period, enforced by a unique constraint on plan id and scheduled date. Every instance runs the
> materializer; it claims due plans with SELECT FOR UPDATE SKIP LOCKED, inserts the run with ON CONFLICT DO
> NOTHING and advances the plan in the same transaction, so a crash either leaves the plan due or the run
> created, and no leader or distributed lock is needed. The scheduled date is the client's local date; the
> trade date is the next trading day on the instrument's venue, and direct debits are sent ahead using the
> payment calendar, which is a different calendar. Each run is funded with the run id as idempotency key,
> either by reserving cash or by a SEPA collection. At the venue's cut-off, funded runs are aggregated into one
> block order per ISIN with the batch id as idempotency key, so all clients get the same average price, and
> fills are allocated pro rata, rounded down, with the residual going to a house account and each allocation
> booked as a ledger journal keyed by run id. Funding failures retry until the cut-off, then fail with a
> notification and pause the plan after repeated failures. A direct-debit return after investing becomes a debt
> with collections and exposure limits. After an outage, a catch-up policy decides between processing and
> skipping so we never buy days late without telling the client."
