# Working with Operations, support and other teams

Back to [README](README.md).

In a broker, "Operations" usually means several groups: **customer support** (talks to customers),
**investment/trade operations** (settlements, corporate actions, reconciliations, breaks, manual
corrections), **platform/SRE** (infrastructure, on-call tooling), and **compliance/risk** as close
partners. They are users of what you build. If they cannot see, explain or fix what your feature does,
they will pay for it with manual work, and customers will pay for it with waiting.

---

## 1. Involve Operations at design time

Questions to ask Operations in the design phase (5 minutes in refinement saves weeks later):
- What will customers ask you about this feature? What do you need to see to answer?
- What manual action might you need to take (cancel, re-run, correct, refund a fee)? Through what tool, with what audit trail?
- Which existing reports or reconciliations does this affect?
- What would a bad day look like for you with this feature live?
- When are your peak hours / cutoffs (market open, settlement cutoffs, month end)? Avoid releasing then.

## 2. Operational readiness

A feature is not "done" when the code is merged; it is done when it can be run safely. Use the
[operational readiness checklist](templates/operational-readiness-checklist.md)
as a go-live gate, reviewed together with Operations, not as a form filled alone the night before.

The essentials, in one breath: *owner and on-call known; dashboards with business and technical metrics;
alerts on user-facing symptoms with a runbook link; logs with correlation ids and no sensitive data;
capacity tested; rollback (flag or deploy) tested; data-fix procedure; support FAQ and back-office view;
dependencies and their failure modes known; release window agreed.*

## 3. Runbooks

A runbook is for a tired person at 3 a.m. who did not write the code. Rules:

- **One runbook entry per alert**, linked from the alert itself.
- Start with **what it means for customers** and **severity guidance**.
- Then: **how to confirm** (dashboard link, query), **likely causes** ordered by probability,
  **safe mitigations** in order (flag off, scale, pause consumer, re-run), **what NOT to do**, and **when to escalate and to whom**.
- Commands and queries are **copy-pasteable** and read-only unless clearly marked.
- **Tested**: walk through it in a game day or during onboarding of a new on-call engineer. A runbook
  nobody has used is a hypothesis.
- Owned and dated; reviewed after each incident that used it.

Example entry (shortened):

> **Alert: `recurring-plan-date-incomplete`**
> **Meaning**: some recurring plans for today's business date have not reached a final state by 11:00 CET.
> Customers may not have their monthly investment executed today.
> **Severity**: SEV3 if under 1% of today's plans; SEV2 if more, or if any duplicate is suspected.
> **Confirm**: dashboard "Recurring plans / today"; query `plan_execution` by status for today.
> **Likely causes**: (1) scheduler trigger missing, (2) portfolio-service cash reservation errors,
> (3) execution-service rejecting orders (instrument suspended?).
> **Mitigate**: if trigger missing, re-run business date via the admin endpoint (idempotent, safe to repeat).
> If downstream errors, check their status channel; do not create orders manually.
> **Do not**: delete `plan_execution` rows (this breaks the duplicate protection).
> **Escalate**: Orders team on-call; if customer comms needed, incident lead + support lead.

## 4. Incidents and customer-impacting bugs

```mermaid
flowchart LR
  D[Detect<br/>alert, support ticket, customer] --> T[Triage<br/>impact, severity, incident lead]
  T --> C[Communicate<br/>channel, status cadence]
  C --> M[Mitigate<br/>stop the bleeding: flag off, rollback, pause]
  M --> R[Resolve<br/>root fix, data correction]
  R --> P[Post-incident review<br/>blameless, actions with owners]
  P -.improves.-> D
```

**Principles**
- **Mitigate before you diagnose.** Turning a flag off or rolling back is often faster than understanding
  the bug. Root-cause analysis can wait until customers stop being affected.
- **One incident lead** coordinates; others investigate. The lead does not dig into code.
- **Communicate on a cadence** (e.g. every 30 minutes for a high severity incident, even if "no change"),
  using the [incident update template](templates/incident-update.md). Silence creates more pings than updates do.
- **Money issues have extra steps**: freeze the damage (pause the job, stop the consumer), quantify affected
  accounts and amounts, agree the correction with trade operations, keep an audit trail, involve compliance
  if reporting obligations might apply. Never "fix the data" directly in production without a reviewed script and a record.
- **Customer-impacting bug found outside an incident** (e.g. a support ticket): reproduce, size the impact
  (how many customers, since when, how much money), decide severity with the PO, fix, and plan remediation
  for affected customers (correction + communication), not just the code fix.
- **Blameless reviews**: ask "what made this possible?" and "why did it make sense at the time?"; produce
  few, specific actions with owners and dates, and follow them up. A review with 15 actions usually has 0 done.

Severity, roughly (each company defines its own; learn theirs in your first week):

| Severity | Typical meaning in a broker |
|---|---|
| SEV1 | Customers cannot trade or see money/positions; incorrect money movements at scale |
| SEV2 | A major feature broken, or a subset of customers affected financially |
| SEV3 | Degraded, workaround exists, limited impact |
| SEV4 | Cosmetic or internal only |

## 5. Cross-team dependencies and API negotiation

Typical in Acme Invest: order-service needs a new endpoint or event field from portfolio-service
(cash reservation with idempotency) and from pricing-service (trading calendar).

How to make dependencies work:
1. **Find them early**: in the RFC, list every team you need and what you need from them.
2. **Talk to the owning team before you design around them**; they may already have something, or a plan.
3. **Contract first**: agree the API or event schema in writing (OpenAPI / AsyncAPI / schema registry),
   including errors, idempotency, rate limits, SLOs and versioning, before either side builds.
4. **Consumer-driven contract tests** or at least shared examples, so a change on one side breaks a
   build, not production.
5. **Unblock yourself**: build against a stub/mock of the agreed contract; offer to contribute the change
   to their service yourself (an "inner source" pull request), respecting their review.
6. **Write down who delivers what by when**, and **check in early**. Escalate when a date slips, with
   options, not complaints: "Their change is now week 7 instead of week 4. Options: we contribute the PR,
   we ship slice 1 without it using a workaround, or we move the date."

API negotiation stance: you are designing for the consumers you have and the ones you will have.
Push for **backward-compatible, additive changes**, explicit versioning (`orders.v1` → `orders.v2` only
for breaking changes, with a migration period), and fields that model the domain, not one consumer's screen.

## 6. Stakeholder updates

Stakeholders want three things: **are we on track, what do you need from me, what changed**. Give it to
them before they ask. Use the [weekly status template](templates/weekly-status-update.md):

- Start with a **RAG status** (green/amber/red) and one sentence why.
- Progress against **milestones/outcomes**, not a list of tickets.
- **Risks and decisions needed**, each with an owner and a date.
- Keep it **short and consistent**: same format, same day, same channel every week.
- **Amber early** is better than red late. Never let a stakeholder learn of a slip from someone else.

Stakeholder map for a feature like recurring investments:

| Stakeholder | Cares about | How often / how |
|---|---|---|
| Product owner | Scope, date, user outcome | Daily informal, weekly written |
| Engineering manager | Delivery risk, team health | Weekly 1:1 |
| Operations / support leads | What changes for them, training, go-live date | At design, before go-live, after launch |
| Compliance | Disclosures, records, sign-off | At design, at sign-off |
| Dependent teams | Contract, dates | When contract changes; weekly while in flight |
