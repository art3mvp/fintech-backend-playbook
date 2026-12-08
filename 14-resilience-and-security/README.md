# 14. Resilience and security expectations

> Two halves of one promise to the customer and the regulator: **the broker keeps working, and it keeps working
> correctly and safely**. Resilience without security is an always-available breach; security without resilience
> is a perfectly protected outage.

## What you must be able to say

1. Failures are normal and often *unknown* outcomes, so every write is idempotent, every call has a timeout, retries are jittered and limited, and breakers and bulkheads stop one dependency from taking down the rest.
2. We degrade honestly (stale data labelled, non-critical features off) but never accept an order we cannot record, never fake success, and never skip a security or risk check to stay up.
3. Consistency across services comes from the outbox, sagas and reconciliation jobs, not distributed transactions; recovery is proven with measured RTO/RPO in game days.
4. Security starts with a STRIDE threat model; customers use OIDC + MFA, services use mTLS/IAM, and every object access checks ownership (BOLA is the top API risk), mapped to OWASP Top 10:2025 and API Security Top 10:2023.
5. Secrets in a manager with rotation, KMS envelope encryption, PII minimised with crypto-shredding for erasure, tamper-evident audit, and a signed, scanned supply chain, all within DORA, GDPR, PCI DSS and PSD2 SCA context.

## How this directory is organised

| Part | Study document | Key snippets |
|---|---|---|
| Resilience | [`resilience/README.md`](resilience/README.md) | [`application-resilience.yml`](resilience/snippets/src/main/resources/application-resilience.yml), [`PricingClient`](resilience/snippets/src/main/java/com/acme/invest/order/pricing/PricingClient.java), [`JitteredBackoff`](resilience/snippets/src/main/java/com/acme/invest/resilience/JitteredBackoff.java) + [`RetryExecutor`](resilience/snippets/src/main/java/com/acme/invest/resilience/RetryExecutor.java), [`IdempotencyService`](resilience/snippets/src/main/java/com/acme/invest/order/idempotency/IdempotencyService.java), [`RedisTokenBucketRateLimiter`](resilience/snippets/src/main/java/com/acme/invest/order/ratelimit/RedisTokenBucketRateLimiter.java) + [`token_bucket.lua`](resilience/snippets/src/main/resources/scripts/token_bucket.lua), [`application-shutdown.yml`](resilience/snippets/src/main/resources/application-shutdown.yml) + [`order-service-deployment.yaml`](resilience/snippets/deploy/order-service-deployment.yaml), [`LedgerPositionReconciliationJob`](resilience/snippets/src/main/java/com/acme/invest/portfolio/reconciliation/LedgerPositionReconciliationJob.java), [`OutboxRelay`](resilience/snippets/src/main/java/com/acme/invest/order/outbox/OutboxRelay.java) |
| Security | [`security/README.md`](security/README.md) | [`SecurityConfig`](security/snippets/src/main/java/com/acme/invest/security/SecurityConfig.java), [`AccountAccessGuard`](security/snippets/src/main/java/com/acme/invest/security/AccountAccessGuard.java), [`OrderController`](security/snippets/src/main/java/com/acme/invest/order/api/OrderController.java), [`PlaceOrderRequest`](security/snippets/src/main/java/com/acme/invest/order/api/PlaceOrderRequest.java), [`OrderSearchRepository`](security/snippets/src/main/java/com/acme/invest/order/persistence/OrderSearchRepository.java), [`EnvelopeEncryptionService`](security/snippets/src/main/java/com/acme/invest/crypto/EnvelopeEncryptionService.java), [`AuditLogAspect`](security/snippets/src/main/java/com/acme/invest/audit/AuditLogAspect.java), [`PartnerApiProperties`](security/snippets/src/main/java/com/acme/invest/config/PartnerApiProperties.java) + [`application-security.yml`](security/snippets/src/main/resources/application-security.yml), [`OutboundUrlPolicy`](security/snippets/src/main/java/com/acme/invest/outbound/OutboundUrlPolicy.java), [`order-service-kms-policy.json`](security/snippets/iam/order-service-kms-policy.json) |
| Security, documents | [`threat-model-order-api.md`](security/threat-model-order-api.md), [`security-review-checklist.md`](security/security-review-checklist.md), [`regulatory-context.md`](security/regulatory-context.md) | |

Suggested order for one sitting: this page → resilience README sections 1-5 and 9 → security README sections 1-3 → threat model → the rest by skim, then the interview questions in all three READMEs out loud.

Mermaid diagrams: circuit breaker state machine, retry storm and saga sequence in the resilience README; trust boundaries in the security README; data-flow diagram in the threat model; the request path below.

## One request, every layer

`POST /v1/accounts/{accountId}/orders` passes through both halves of this chapter. Being able to narrate this path is the best single answer to "how do you make a service resilient and secure?"

```mermaid
flowchart TD
    A["Mobile app<br/>Idempotency-Key, Bearer token"] --> B["Edge: WAF + gateway<br/>TLS, per-IP rate limit, body size limit"]
    B --> C["order-service filter chain<br/>JWT: RS256 pinned, iss, aud, exp"]
    C --> D["Per-customer token bucket<br/>429 + Retry-After"]
    D --> E["@PreAuthorize ownership check<br/>account belongs to caller? (BOLA)"]
    E --> F["@Valid PlaceOrderRequest<br/>allowlist validation, no mass assignment"]
    F --> G["Pricing call: timeout, retry+jitter,<br/>breaker, bulkhead, stale fallback"]
    G --> H["One DB transaction:<br/>idempotency key + order + outbox + audit"]
    H --> I["202 Accepted<br/>(or replayed response)"]
    H --> J["Outbox relay to orders.v1<br/>at-least-once, consumers dedupe"]
    J --> K["Saga: reserve cash, route, fills<br/>compensate before the pivot"]
    K --> L["Reconciliation jobs<br/>ledger vs positions vs venue"]
```

## Where resilience and security meet

| Topic | Resilience view | Security view | The combined rule |
|---|---|---|---|
| Rate limiting | Protects capacity from runaway clients | Stops credential stuffing, scraping, order spam (API4, API6) | Per-customer token bucket + edge per-IP; fail-open/closed is decided per endpoint |
| Idempotency | Makes retries safe | Stops replayed requests creating duplicate trades | Keys scoped to the authenticated account so one customer cannot replay or read another's |
| Timeouts and limits | Prevent resource exhaustion | DoS resistance; bounded pages and bodies | Every input and every wait is bounded |
| Fail open vs fail closed | Availability prefers open | Security prefers closed | Authorisation, validation and risk checks always fail closed; only capacity protections may fail open, explicitly (A10:2025) |
| Fallbacks | Keep serving during outages | A fallback must not bypass auth, SCA or risk checks | Degrade features, never controls |
| Health endpoints | Probes need them | Actuator can leak config | Only health/info/prometheus, separate management port |
| Logs and audit | Diagnose incidents | Evidence, non-repudiation | Logs for engineers (no PII), audit for evidence (complete, tamper-evident) |
| Supply chain | A bad release is an outage | A malicious release is a breach | Signed, scanned artefacts, canary deploys, fast rollback |
| DR and backups | Restore service | Ransomware, account compromise | Immutable, isolated backups, tested restores |
| Regulation | DORA/UK op-res: impact tolerances, testing | DORA incidents, GDPR, PCI, PSD2 | Design so compliance is provable: tests, metrics, audit, inventories |

## Common mistakes / red flags (cross-cutting)

- A fallback or "degraded mode" that skips authentication, ownership, SCA or pre-trade risk checks to stay available.
- An exception in a security check that ends in "allow" (fail open by accident).
- Retrying non-idempotent calls, or idempotency keys not scoped to the caller.
- Health/readiness checks that include downstream services, or expose sensitive actuator endpoints.
- Treating "inside the VPC" as both "reliable" and "trusted": it is neither.
- Logging full requests "for debugging" during an incident, leaking tokens and PII into long-lived logs.
- RTO/RPO, threat models and checklists that exist only as documents and are never tested.

## Interview questions (cross-cutting)

1. **How do you make the place-order endpoint both resilient and secure?** Narrate the request path above: edge limits, JWT validation, per-customer rate limit, ownership check, validation, protected pricing call with honest fallback, one transaction with idempotency key + order + outbox + audit, saga downstream, reconciliation as safety net.
2. **Pricing is down. What does the customer experience?** Breaker opens after the threshold; UI shows last prices labelled "delayed"; LIMIT orders may still be accepted if pre-trade checks have what they need within tolerance; MARKET orders requiring a fresh price are rejected with a clear message; cancels always work. No fake prices.
3. **The database is down. What happens to new orders?** We reject with 503 and `Retry-After`. We do not buffer orders in memory or in a queue we cannot reconcile, because an accepted order must be durable and unique.
4. **What should fail open and what should fail closed?** Capacity protections (e.g. a Redis-based rate limiter on order placement) may fail open by explicit decision. Authentication, authorisation, input validation, SCA and risk checks always fail closed.
5. **How do idempotency keys relate to security?** They prevent replays creating duplicates; they must be scoped by account so a key cannot be used to read another customer's stored response; the request hash detects key reuse with a different payload.
6. **What would you monitor for both resilience and security?** Error rates and latency per dependency, breaker transitions, consumer lag, outbox age, recon breaks; 401/403/429 spikes, denials on foreign account ids (BOLA probing), JWT validation failures, unusual order velocity per customer.
7. **How does DORA affect day-to-day engineering?** Incident detection and classification, tested backup and recovery, resilience testing, and a register and contractual review for ICT third parties; adding a SaaS dependency to a critical flow is a compliance event, not just a code change.
8. **A security patch for a critical library must go out during market hours. How?** Assess reachability and exposure; if urgent, ship through the normal pipeline with canary and fast rollback rather than a manual hotfix; avoid schema changes in the same release; communicate the change window; verify with SCA and smoke tests.
9. **How do you test that your resilience and security controls work?** Unit and integration tests for breakers, retries and BOLA (foreign ids), contract tests on response shapes, chaos experiments and game days, DAST and pen tests mapped back to the threat model, restore drills that measure RTO.
10. **Why are reconciliation jobs relevant to security too?** They detect unauthorised or erroneous changes (an insider edit, a bug, a replay) that bypassed request-level controls: integrity is verified continuously, not assumed.
11. **What is your stance on PII in Kafka events?** Avoid it: reference ids only. If unavoidable, encrypt with per-customer keys (crypto-shredding) and control retention; never in keys, headers or metric labels.
12. **How do you handle a leaked secret found in Git history?** Rotate immediately (assume compromised), check access logs for use, then remove from history and add scanning to prevent recurrence; post-incident review.

## Explain it in 60 seconds

"For a broker I treat resilience and security as one design. The network fails and outcomes are often unknown, so writes are idempotent with keys and unique constraints, calls have timeout budgets, retries are few and jittered, and breakers, bulkheads and rate limits contain damage. I degrade honestly: delayed prices are labelled, but I never accept an order I cannot record and never let a fallback skip a security or risk check; those always fail closed. Across services I use the outbox and sagas, and reconciliation jobs prove that ledgers and positions agree. On security, I threat-model the order API with STRIDE, validate JWTs in every service, use mTLS or IAM between services, and check ownership on every object because BOLA is the top API risk. Secrets come from a manager and rotate, data is encrypted with KMS envelope encryption, PII is minimised and crypto-shredded, every action is audited tamper-evidently, and the pipeline is scanned and signed. And because DORA and the UK regime expect it, recovery and resilience are tested, not assumed."
