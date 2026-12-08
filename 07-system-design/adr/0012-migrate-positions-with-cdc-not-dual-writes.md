# ADR-0012: Move positions and cash balances out of the monolith using CDC + backfill, not application dual writes

- **Status:** Accepted
- **Date:** 2026-11-30
- **Deciders:** portfolio-service tech lead, order-service tech lead, platform architect
- **Consulted:** operations (reconciliation team), security, compliance
- **Related:** ADR-0009 (portfolio-service owns positions), `evolving-architectures.md`

## Context

Positions and cash balances still live in the `broker_core` monolith database. The monolith updates
them in the same transaction that books a fill. We are extracting `portfolio-service` so it can:
- serve real-time valuation without loading the monolith database (valuation queries caused two
  read-latency incidents at market open last quarter);
- be deployed in a second region for the upcoming country launch.

The monolith keeps booking fills for at least two more quarters, so for a period **both** systems
must have the same positions. Positions are financially sensitive: a client seeing a wrong
quantity is a regulatory complaint; selling shares that do not exist is a real loss.

## Decision drivers

1. Zero chance of the two copies diverging silently (divergence must be detected within minutes).
2. No client-visible downtime and no freeze of trading.
3. Every step reversible until the final cut-over.
4. Minimal change to the monolith (small team owns it, slow release train).

## Options considered

### Option A: Dual writes from the monolith (write DB, then call portfolio-service)
- Pros: conceptually simple; portfolio-service gets "business" events.
- Cons: two writes without a shared transaction. Any crash, timeout or deploy between the two
  writes creates divergence, and retries need idempotency in a code base we want to touch least.
  Ordering between concurrent fills on the same position is not guaranteed over HTTP.
- Verdict: rejected. It fails driver 1 by construction; the failure window is small but at our
  volume "rare" happens daily.

### Option B: Change data capture on the monolith tables (Debezium on the DB log) + one-off backfill
- Pros: the DB commit log is the single source of truth, so the copy cannot miss a committed write
  or see an uncommitted one; ordering per row follows commit order; zero change to monolith code.
- Cons: events are table-shaped (row images), not domain events, so portfolio-service needs an
  anti-corruption translator; schema changes in the monolith can break the pipeline; one more
  piece of infrastructure (connector, replication slot) to operate. An unconsumed replication
  slot makes the source database retain log, so slot lag needs an alert.
- Verdict: chosen.

### Option C: Transactional outbox inside the monolith
- Pros: proper domain events, same atomicity as B.
- Cons: requires changing every code path that touches positions in the monolith (many, some
  undocumented). Good end state, too slow as a first step.
- Verdict: deferred; revisit once the monolith's fill booking is itself extracted.

### Option D: Do nothing (read replica for valuation)
- Buys time for driver "load", does nothing for the second region. Rejected as a long-term answer,
  used as a short-term mitigation.

## Decision

Option B. Sequence:
1. Start CDC on `positions` and `cash_balances` from a recorded log position; buffer the stream.
2. Backfill a consistent snapshot into portfolio-service (the connector's snapshot mode or an export
   at a known log position), then apply the buffered stream from that position. Apply is
   idempotent: upsert guarded by the source row version / log position, so replays are harmless.
3. Shadow phase: portfolio-service serves no client traffic; a reconciler compares both stores
   every 5 minutes (counts + per-account checksums) and on every fill sample. Target: zero
   unexplained differences for 10 consecutive trading days.
4. Read cut-over behind a feature flag, by cohort (staff, 1%, 10%, 50%, 100%), with the old read
   path kept warm for instant rollback.
5. Write cut-over (fill booking moves to portfolio-service) is a separate, later ADR.

## Consequences

- **Positive:** valuation load leaves the monolith; portfolio-service can be replicated to a new
  region; migration is reversible until step 5.
- **Negative:** replication lag (seconds) between monolith and portfolio-service during the
  transition. Accepted for *display*; not acceptable for *trading decisions*, so sell-side
  position checks keep calling the monolith until step 5.
- **Risks:** monolith schema change breaks the connector -> CI contract test on the captured
  tables; slot lag grows -> alert on lag in bytes and seconds; translator bug -> reconciler alarms.
- **Follow-ups:** contract test, lag alerts, reconciler dashboard, runbook "CDC connector down".
  Revisit when fill booking leaves the monolith (expected next half-year).

## Validation

Success = 10 trading days with zero unexplained reconciliation differences, p99 valuation latency
below the SLO from portfolio-service, monolith DB read IOPS at market open reduced measurably.
Rollback trigger = any unexplained difference on a client-visible read: flip the flag back.
