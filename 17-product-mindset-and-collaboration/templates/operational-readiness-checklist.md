# Operational readiness checklist

> Go-live gate for a new service or customer-facing feature. Review it **with Operations/support**, not
> alone. Mark each item Done / N/A (with reason) / Accepted risk (with owner). Adapt to your company's own standards.

**Feature / service**: ____________ **Owner team**: ____________ **Go-live date**: ____________
**Reviewed with**: Ops ______ Support ______ Security ______ Compliance ______

## 1. Ownership
- [ ] Owning team and on-call rotation defined; escalation path documented.
- [ ] Service catalogue / README updated (purpose, owners, dependencies, links).

## 2. Observability
- [ ] Business metrics (e.g. plans executed/skipped by reason) and technical metrics (latency, error rate, consumer lag) exported.
- [ ] Dashboard shared with Product and Operations; business and technical panels together.
- [ ] Structured logs with correlation id / order id / plan id; **no personal or secret data** in logs.
- [ ] Distributed tracing across the new flow.
- [ ] Alerts on **user-facing symptoms** with thresholds agreed; each alert links to a runbook entry.
- [ ] Alerts tested (fired at least once in a test environment).

## 3. Resilience and capacity
- [ ] Expected load and peak (e.g. market open, month start) estimated; load tested with margin.
- [ ] Timeouts, retries with backoff and idempotency on every external call.
- [ ] Behaviour when each dependency is down is known and acceptable (degrade, queue, fail fast).
- [ ] Dead-letter handling and replay procedure for consumers.
- [ ] Rate limits / quotas of dependencies and vendors checked.

## 4. Data and money correctness
- [ ] Idempotency keys and unique constraints for financial operations.
- [ ] Reconciliation (internal vs downstream/external) in place, with alerting on breaks.
- [ ] Audit trail: who/what changed what, when.
- [ ] Data correction procedure: reviewed scripts, four-eyes approval, record of changes.
- [ ] Schema migrations are backward compatible; rollback does not require reverse migration.
- [ ] Data retention and privacy requirements confirmed.

## 5. Release and rollback
- [ ] Feature flag in place, default OFF; both paths tested; owner and removal date set.
- [ ] Rollout plan with audiences and go/no-go criteria per step.
- [ ] Rollback tested (flag off and/or redeploy previous version); time to roll back known.
- [ ] Release window avoids business peaks and cutoffs; change approved per company process.

## 6. Security and compliance
- [ ] Threat model or security review done for new endpoints/data flows.
- [ ] AuthN/AuthZ checked (account ownership on every request).
- [ ] Secrets in a secret manager; dependencies scanned.
- [ ] Regulatory requirements signed off (disclosures, records, reporting) by the right person.

## 7. Support and operations readiness
- [ ] Runbook entries for each alert and for common manual operations (e.g. re-run a business date).
- [ ] Support FAQ / macros: what customers will ask and the answers.
- [ ] Back-office view: support can see the state and history of the customer's object.
- [ ] Manual fallback procedure if the feature must be switched off.
- [ ] Walkthrough / training session held with Operations and support.
- [ ] Hypercare period defined (who watches what, for how long, daily check-in).

## 8. Success measurement
- [ ] Success metric, target, guardrails and review dates agreed with Product.
- [ ] Launch review scheduled.

**Sign-off**: Engineering ______ Product ______ Operations ______ Date ______
