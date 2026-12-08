# Evolving an existing architecture to achieve new goals

Greenfield design is half of the interview. The other half sounds like: "Here is what we have today.
We need X by next year. What would you do?" The interviewer wants to see that you **change running
systems safely**: incrementally, reversibly, measurably, and with the decision written down.

---

## 1. A framework for "evolve this system" questions

```mermaid
flowchart LR
    A[1. Current state<br/>and its measured pain] --> B[2. Goals<br/>as measurable outcomes]
    B --> C[3. Gap analysis<br/>what blocks each goal]
    C --> D[4. Target architecture<br/>just enough]
    D --> E[5. Incremental path<br/>reversible steps]
    E --> F[6. Risks, metrics,<br/>rollback triggers]
    F --> G[7. Decision record<br/>ADR]
```

1. **Current state:** draw what exists, with numbers and pain: "orders are a synchronous call chain inside
   a monolith; market-open p99 is 2 s; one deploy per two weeks; one database for everything".
2. **Goals as outcomes**, not technologies: "launch in a second country in 6 months", "5x order volume",
   "independent deploys for the order team", "p99 < 300 ms at the open". Kafka is not a goal.
3. **Gap:** for each goal, what in the current system blocks it. Not everything needs to change.
4. **Target:** the *minimum* architecture that meets the goals. Resist redesigning the world.
5. **Path:** a sequence of steps, each shippable, each reversible, each delivering value or reducing risk.
6. **Risks and metrics:** how you know a step worked, and when you roll back.
7. **ADR:** the decision, the alternatives, the trade-offs (template in [adr/0000-template.md](adr/0000-template.md)).

What to say:
> "Before proposing anything I'd like to understand what hurts today and how we'd measure success. Then I'll
> propose the smallest target that meets the goals and, more importantly, an incremental path where every
> step can be rolled back."

---

## 2. Strangler fig

**Idea.** Put a routing layer in front of the old system; build new functionality (or re-build existing
functionality) behind it, one slice at a time; route traffic slice by slice to the new implementation;
the old system shrinks until it can be removed.

```mermaid
flowchart LR
    c[Clients] --> r[Routing facade<br/>API gateway / proxy]
    r -->|/orders/* 10% -> 100%| n[order-service<br/>new]
    r -->|everything else| m[Monolith]
    n -.->|ACL: translate| m
    m -.->|CDC events| n
```

**How to slice.** By capability with clear boundaries (order placement, then order history, then cancel),
not by technical layer. Start with a slice that is valuable, contained, and low-risk; avoid the most
entangled part first.

**Key techniques**
- **Routing facade** with per-route, per-cohort switching (feature flag or gateway weight).
- **Anti-corruption layer (ACL):** the new service talks to the monolith through a translator so the old
  model does not leak into the new domain.
- **Data first or code first?** Usually code first with the data still in the monolith (via API or CDC
  read model), then move the data with the migration recipe in section 6.
- **Shadow traffic** before switching: send a copy of real requests to the new path, compare results, discard
  them (only for reads, or writes against a sandbox).

**Risks.** The facade becomes a bottleneck or a single point of failure; the "last 20%" never gets migrated
and you run two systems forever. Mitigate with an explicit decommission milestone and metrics on remaining
monolith traffic.

---

## 3. Monolith to services

**First question: should you?** Good reasons: teams blocked on each other's releases; parts with very
different scaling or availability needs; a regulatory or residency boundary; fault isolation for a critical
path. Bad reasons: fashion, "microservices are modern", a single team of six.

**Often better first: the modular monolith.** Enforce module boundaries inside one deployable (packages
with explicit APIs, no cross-module table access, architecture tests). It gives clear ownership and makes the
later split cheap. See [../02-spring-architecture-mvc-vs-hexagonal/](../02-spring-architecture-mvc-vs-hexagonal/).

**Finding seams.** Bounded contexts (orders, portfolio, pricing, notifications) and their data ownership.
A seam is good when the data it needs can be owned by it, and the interactions across it are few and
asynchronous-friendly.

**Splitting the database** is the real work:
1. Identify tables per module; stop cross-module joins in code (replace with API calls or read models).
2. Move tables to a separate schema with the module as the only writer.
3. Then to a separate database (migration recipe, section 6).
4. Replace cross-module transactions with sagas plus idempotency and reconciliation.

**What you lose:** local transactions, simple joins, easy refactoring across modules, simple debugging.
**What you need before splitting:** CI/CD per service, observability with distributed tracing, contract
tests, on-call ownership, platform for service creation.

---

## 4. Synchronous to event-driven

**Why.** Synchronous chains multiply unavailability and latency; every new consumer of "order filled"
requires a change in the producer. Events decouple producers from consumers.

**Incremental path**
1. **Publish events reliably alongside the existing sync flow** (outbox in the producer). Nobody consumes yet.
2. **Build consumers in shadow mode:** they process events and write to their own store, but the sync path is
   still authoritative. Compare outcomes (reconciliation job).
3. **Switch** consumers one by one to be authoritative behind a flag; remove the corresponding sync call.
4. **Keep sync where it belongs:** queries that need an immediate answer, commands where the caller must know
   the outcome now (or use async with a status resource).

**What changes for clients and the business**
- Eventual consistency becomes visible: "order accepted" before "order validated". UX must show pending
  states; APIs return 202 and status resources.
- Debugging needs correlation ids and tracing across async hops (`EventEnvelope.correlationId`).
- Ordering, duplicates and schema evolution become everyday concerns (see [../03-kafka-event-driven/](../03-kafka-event-driven/)).

**Events vs commands.** Events state facts ("OrderFilled"), owned by the producer, any number of consumers.
Commands ask for action ("ReserveCash"), have one handler, and expect a reply. Do not disguise commands as
events; it hides coupling.

---

## 5. Expanding to a new country

A classic evolution question because it touches everything. Work through dimensions:

| Dimension | Questions | Architectural answer |
|-----------|-----------|----------------------|
| Legal entity and licence | Same entity with passporting, or a local entity? | Entity becomes a first-class attribute of accounts, ledgers, reports |
| Regulation | Local rules on top of the common regime (e.g. EU-wide rules plus national specifics), local regulator reporting | Per-country rule modules/config; reporting pipelines per regulator |
| Data residency and privacy | Must client data/records stay in-country or in-region? | Regional deployment of account-bound services and stores; global services hold only non-personal data (instrument reference data, prices); pseudonymised ids across regions |
| Currency | New account currency? Local payment schemes? | `Money` everywhere already; FX for cross-currency trades; ledger per currency; local payment adapters |
| Tax | Withholding, local tax reports, tax-advantaged accounts | Tax engine per country; annual statements; account types |
| Market access | Local venues, local instruments, trading hours | Venue adapters in execution-service, calendars as data, instrument availability per country |
| Language and formats | Translations, number/date formats, documents (e.g. KIDs per language) | i18n resources, per-locale templates, document catalogue per language |
| Time zones | Local cut-offs, quiet hours, statements by local date | Store instants in UTC, business dates with explicit zones |
| Customer support and operations | Local hours, local escalation | Ops tooling partitioned by country |

**Principles to state**
- **Country is data, not code:** `if (country == IT)` scattered everywhere does not scale. Use configuration,
  strategy interfaces per country (sealed types), and per-country feature flags.
- **Cell / regional architecture:** deploy a copy of the account-bound stack per region ("cell"), with a
  routing layer by account home region. Blast radius shrinks; residency is natural; global services stay few.
- **Launch behind flags:** staff accounts, then a closed beta, then public; dark launch integrations first
  (local payment scheme in sandbox, venue in test).
- Details on money, FX and localisation: [../10-multicurrency-and-localization/](../10-multicurrency-and-localization/).

---

## 6. Zero-downtime data migration

The recipe for moving data between schemas, stores or services while traffic continues. Example:
positions move from the monolith database to portfolio-service (filled ADR:
[adr/0012-migrate-positions-with-cdc-not-dual-writes.md](adr/0012-migrate-positions-with-cdc-not-dual-writes.md)).

```mermaid
flowchart LR
    P0[0. Expand<br/>new store + schema] --> P1[1. Start sync<br/>CDC from a log position]
    P1 --> P2[2. Backfill<br/>snapshot then catch up]
    P2 --> P3[3. Verify<br/>reconcile + shadow reads]
    P3 --> P4[4. Cut over reads<br/>by cohort, flag]
    P4 --> P5[5. Cut over writes]
    P5 --> P6[6. Contract<br/>remove old path and data]
```

### Dual writes vs CDC

| | Application dual write | CDC from the source's log |
|--|------------------------|---------------------------|
| How | App writes old store and new store (or calls new service) | Capture committed changes from the DB log and apply to the new store |
| Consistency | Breaks on crash/timeout between the two writes; ordering across concurrent writers not guaranteed | Everything committed is captured, in commit order per row; nothing uncommitted leaks |
| Code change in the legacy system | Every write path | None (configuration and permissions) |
| Event shape | Domain-shaped (you write it) | Table-shaped (needs a translator / ACL) |
| Operational cost | Low infrastructure, high correctness risk | A connector to run; log retention to watch |
| Verdict | Only with an outbox (which is CDC on your own table) | Default choice for migrations |

**Dual writes are acceptable** only if the second write is made idempotent and a reconciliation job repairs
divergence, i.e. when you are effectively building CDC by hand.

### Backfill without losing concurrent changes

1. Record the current log position *L*, start capturing from *L* (buffer).
2. Take a consistent snapshot as of *L* (or let the connector snapshot and then stream).
3. Load the snapshot into the new store.
4. Apply the stream from *L*. Apply must be **idempotent and version-guarded**: an upsert that only wins if
   the incoming version/log position is newer. Then replays and overlaps between snapshot and stream are harmless.

### Verify before trusting

- **Reconciliation:** counts, sums, per-entity checksums (e.g. hash of positions per account), continuously.
- **Shadow reads (dark reads):** serve from the old store, also read the new one, compare, log differences.
  Target: zero unexplained differences for a defined period.
- **Shadow traffic:** replay a copy of production requests against the new service, compare responses.

### Cut-over

- **Reads first**, by cohort behind a flag (staff, 1%, 10%, 50%, 100%), the old path kept warm.
- **Writes later**, separately: switch the writer, reverse the sync direction if rollback must remain possible
  (new -> old via CDC), and keep it until confidence is high.
- **Contract:** remove the old code path, the flag, and finally the old data (respecting retention rules).

### Schema changes in one database: expand/contract

Same idea at small scale. To rename a column: (1) add the new column, (2) write both (in one transaction, so
this dual write is safe), (3) backfill, (4) read from new, (5) stop writing old, (6) drop old. Each step is a
separate deploy, so a rollback of the application never meets an incompatible schema. Depth:
[../05-aurora-sql/](../05-aurora-sql/).

---

## 7. Feature flags

**Kinds** (they have different lifetimes and owners):
| Kind | Purpose | Lifetime |
|------|---------|----------|
| Release flag | Merge unfinished work, release when ready (trunk-based development) | days to weeks, then delete |
| Ops flag / kill switch | Turn off an expensive or failing feature fast (e.g. disable market orders when pricing is degraded) | permanent, documented in runbooks |
| Experiment flag | A/B test | duration of the experiment |
| Permission / entitlement flag | Feature for a country, a client segment, a plan | long-lived: really configuration |
| Migration flag | Route reads/writes between old and new store by cohort | duration of the migration |

**Rules**
- Evaluate flags at the edge of a use case, not deep inside loops; log the flag state with the decision (audit).
- Flags in finance are **behaviour that regulators may ask about**: record which version of the logic served a
  client at a given time.
- Every release flag has an owner and an expiry date; stale flags are tech debt and an outage risk (a flag
  flipped years later reactivates dead code).
- Test both paths in CI while a flag exists.
- Flags make deploy and release separate events: **deploy dark, release by flag, roll back by flag**.
  Deployment strategies: [../15-git-flow-and-delivery/](../15-git-flow-and-delivery/).

---

## 8. Writing and justifying the decision (ADR)

An Architecture Decision Record captures one decision: context, drivers, options, decision, consequences.
Short (1-2 pages), immutable once accepted (superseded by a new ADR rather than edited), stored next to the
code.

**Why it matters in an interview:** you are being evaluated on judgement. An ADR structure makes your
judgement visible: *ranked* drivers, *real* alternatives (including "do nothing"), and *accepted* downsides.

How to justify out loud:
> "I'd write an ADR. The drivers, in order, are: no chance of silent divergence, no downtime, reversibility,
> and minimal change to the monolith. Dual writes fail the first driver by construction. An outbox in the
> monolith is the best end state but too much change now. CDC meets all four at the cost of operating a
> connector and translating table-shaped events, which I accept. We validate with ten trading days of zero
> unexplained reconciliation differences, and the rollback is a flag flip until writes move."

- Template: [adr/0000-template.md](adr/0000-template.md)
- Filled example: [adr/0012-migrate-positions-with-cdc-not-dual-writes.md](adr/0012-migrate-positions-with-cdc-not-dual-writes.md)

**Decision matrix** (useful when options are close): list drivers as rows with weights, options as columns,
score 1-5. The scores matter less than the discussion they force; never present the matrix as objective.

---

## 9. Worked evolution example (practise this one out loud)

> "Acme Invest today: a Spring monolith on one PostgreSQL database, synchronous internally. Goals for next
> year: launch in a second EU country with its own data-residency requirement, handle 5x order volume at the
> open, and let the order team deploy independently."

1. **Measure first:** where is the time spent at the open (DB locks on balances? connection pool? the pricing
   call?), deploy frequency and lead time, incident history.
2. **Modularise:** enforce module boundaries for orders, portfolio, pricing, notifications inside the monolith;
   introduce an outbox and publish domain events (no consumers yet).
3. **Extract order-service** with the strangler fig: routing facade, order placement first, data via CDC +
   backfill, shadow reads, cut-over by cohort; cash reservations move to an async saga with idempotency.
4. **Scale the hot path:** reservation as a single conditional update (removes the lock contention), read
   models for order history and portfolio (removes 20:1 reads from the primary), pre-scaling before the open.
5. **Country launch as a cell:** a regional deployment of account-bound services with resident data; global
   reference data and prices replicated in; routing by home region; per-country config and flags; local
   payment scheme adapter.
6. **Write ADRs** for each irreversible-ish step (saga vs sync, CDC vs dual writes, cells vs single region).
7. **Metrics:** p99 at the open, orders/s capacity test results, deploys per week for the order team,
   reconciliation breaks (must stay zero), time to launch the country.

The order matters: **modularise before you distribute**, **move data with CDC, not dual writes**, **reads before
writes**, **flags for every cut-over**.

---

## Interview questions (evolution-specific)

1. **What is the strangler fig pattern and its main risk?** Incrementally route slices of functionality from an
   old system to a new one behind a facade. Main risk: never finishing, so you run two systems; mitigate with
   decommission milestones and metrics on remaining legacy traffic.
2. **Dual writes or CDC for migrating a table?** CDC: it captures exactly what was committed, in order, without
   code changes in the legacy system; dual writes diverge on any failure between the two writes.
3. **How do you backfill without missing concurrent updates?** Start capture at a log position, snapshot as of
   that position, load, then apply the stream from that position with idempotent, version-guarded upserts.
4. **How do you know the new store is correct before switching?** Continuous reconciliation and shadow reads
   with an explicit exit criterion (e.g. N days of zero unexplained differences).
5. **What changes when moving from sync calls to events?** Visible eventual consistency (pending states, 202 +
   status), duplicates and ordering, schema evolution, observability via correlation ids; benefits are
   decoupling and resilience.
6. **How would you add a new country without forking the code base?** Country as data and strategies,
   per-country config and flags, regional cells for residency, adapters for local payment schemes and venues.
7. **Why write ADRs?** To make decisions reviewable: context and ranked drivers explain *why*, so future engineers
   can tell whether the decision still holds when the context changes.
