# Threat model: Acme Invest order API (`order-service`)

> A living document. Review it when the design changes (new endpoint, new dependency, new data), not once a year.
> Method: data-flow diagram, then STRIDE per element and per data flow, then abuse cases, then rated actions.
> Four questions drive it: What are we building? What can go wrong? What are we doing about it? Did we do a good job?

## 1. Scope

In scope:

- `POST /v1/accounts/{accountId}/orders` (place order, with `Idempotency-Key`)
- `DELETE /v1/accounts/{accountId}/orders/{orderId}` (cancel)
- `GET /v1/accounts/{accountId}/orders[/{orderId}]` (list / read)
- The `order-service` → `execution-service` routing path, and the `orders.v1` events it emits.

Out of scope here (separate models): login and MFA at the identity provider, the cash top-up and withdrawal flows
(payments, PSD2 SCA), the market venue connectivity inside `execution-service`.

## 2. Assets (what an attacker wants, what we must protect)

| Asset | Why it matters | Security property |
|---|---|---|
| Customer holdings and cash | Direct financial loss | Integrity, availability |
| Order integrity (side, quantity, price, account) | A changed order is a wrong trade the firm may have to compensate | Integrity, non-repudiation |
| Order flow before execution | Knowing large orders in advance enables front-running | Confidentiality |
| Customer PII (name, tax id, address) | GDPR breach, identity fraud | Confidentiality |
| Access tokens, service credentials, KMS access | Lead to everything above | Confidentiality |
| Audit trail | Needed to prove who did what, to the customer and the regulator | Integrity, availability |
| Market access (`execution-service` → venue) | Abuse can cause market harm and regulatory breaches | Integrity, availability |

## 3. Actors

- **Customer** (legitimate, authenticated, may make mistakes or retry aggressively).
- **External attacker** without credentials; or **account-takeover attacker** with a stolen session/token.
- **Malicious customer** with valid credentials trying to reach other accounts (BOLA) or abuse business flows.
- **Compromised dependency**: a library, a container base image, a CI action.
- **Insider**: engineer or operator with production or data access.
- **Partner / downstream service** returning malicious or malformed data.

## 4. Data-flow diagram and trust boundaries

```mermaid
flowchart LR
  subgraph TB1["Untrusted: Internet"]
    APP["Mobile / web app"]
    ATK["Attacker"]
  end
  subgraph TB2["Edge (AWS account: edge)"]
    WAF["CloudFront + WAF"]
    GW["API Gateway / ALB<br/>TLS termination, coarse rate limit"]
  end
  IDP["Identity provider<br/>(OIDC, MFA)"]
  subgraph TB3["Private VPC: trading workloads"]
    ORD["order-service"]
    EXE["execution-service"]
    PRC["pricing-service"]
    DB[("Aurora: orders, idempotency_keys,<br/>outbox, audit")]
    K[["Kafka (MSK)<br/>orders.v1 / executions.v1"]]
  end
  subgraph TB4["Security services"]
    KMS["KMS"]
    SM["Secrets Manager"]
  end
  VENUE["Market venue / broker<br/>(external, contracted)"]

  APP -- "HTTPS + Bearer JWT" --> WAF --> GW --> ORD
  ATK -. "probing" .-> WAF
  APP -- "OIDC login" --> IDP
  ORD -- "JWKS fetch" --> IDP
  ORD -- "mTLS / mesh identity" --> PRC
  ORD -- "SQL over TLS, IAM auth" --> DB
  ORD -- "TLS + IAM/SASL" --> K
  K --> EXE
  EXE -- "FIX / API over private link" --> VENUE
  ORD -- "IAM role" --> KMS
  ORD -- "IAM role" --> SM
```

Every arrow that crosses a subgraph border is a trust boundary: it is where we authenticate, authorise, validate,
and log. The most important ones are Internet → edge, edge → `order-service` (the token is validated here, not
only at the gateway), and `execution-service` → venue (the point of no return for an order).

## 5. STRIDE analysis

Ratings: Likelihood (L) and Impact (I) as Low / Medium / High. Status: Done, Planned, Accepted.

### 5.1 Spoofing (pretending to be someone else)

| # | Threat | L | I | Mitigation | Status |
|---|---|---|---|---|---|
| S1 | Stolen or phished credentials used to place orders | M | H | MFA at the IdP; step-up auth for risky actions (new device, large notional); short-lived access tokens (minutes) with refresh token rotation; device binding | Done / step-up Planned |
| S2 | Forged JWT: `alg: none`, HS256 signed with the public key, expired or foreign-issuer token | L | H | Decoder pinned to RS256, keys only from IdP JWKS, issuer + audience + expiry validated (`SecurityConfig`) | Done |
| S3 | Token for another API replayed against order API | M | H | Audience check `aud` contains `order-api` | Done |
| S4 | A workload inside the VPC calls `execution-service` pretending to be `order-service` | L | H | mTLS with workload identity (service mesh) or SigV4/IAM; network policy allows only `order-service` → `execution-service` | Planned |
| S5 | Identity taken from a header (`X-Customer-Id`) instead of the token | M | H | Customer id read only from the verified token's `sub`; gateway strips inbound identity headers | Done |

### 5.2 Tampering (changing data or code)

| # | Threat | L | I | Mitigation | Status |
|---|---|---|---|---|---|
| T1 | Client sets fields it must not control (`status`, `fees`, `accountId` in body) | M | H | Dedicated `PlaceOrderRequest` DTO, unknown fields rejected, explicit mapping (no entity binding) | Done |
| T2 | Negative or absurd quantity/price (overflow, precision tricks, `1e308`) | M | H | Bean Validation bounds (`@DecimalMin`, `@Digits`), `BigDecimal` only, domain checks (lot size, price collars vs reference price, max notional) | Done |
| T3 | SQL/JPQL injection through filters or sort | L | H | Bound parameters, allowlisted sort (`OrderSearchRepository`), SAST rule | Done |
| T4 | Event tampering on Kafka (`orders.v1`) by another workload | L | H | Kafka ACLs: only `order-service` principal may write `orders.v1`; TLS; schema validation at consumers | Planned |
| T5 | Malicious dependency or build step alters the artefact | L | H | Dependency pinning + SCA, SBOM, signed images, admission policy only runs signed digests | Planned |
| T6 | Insider edits an order or position directly in the DB | L | H | No standing prod write access (break-glass with approval and session recording); DB audit; reconciliation jobs detect drift | Done / Planned |

### 5.3 Repudiation (denying an action)

| # | Threat | L | I | Mitigation | Status |
|---|---|---|---|---|---|
| R1 | Customer claims "I never placed that order" | M | M | Audit record per attempt: actor `sub`, OAuth client, device id, IP, time, request digest, outcome (`AuditLogAspect`); IdP login and MFA logs kept and correlatable; order confirmations sent | Done |
| R2 | Operator denies a manual correction | L | H | All back-office actions go through audited tools, never raw SQL; four-eyes approval for corrections | Planned |
| R3 | Audit records deleted or edited | L | H | Append-only table (INSERT-only grant), shipped to a separate account with object lock; hash chaining | Planned |

### 5.4 Information disclosure

| # | Threat | L | I | Mitigation | Status |
|---|---|---|---|---|---|
| I1 | BOLA/IDOR: customer A reads or cancels customer B's orders by changing `accountId`/`orderId` | H | H | `@PreAuthorize("@accountAccess...")` on every endpoint, queries scoped by `account_id`, tests that call with a foreign account and expect 403/404 | Done |
| I2 | Excessive data in responses (internal venue, risk flags, other holders of a joint account) | M | M | Explicit response records, contract tests on response shape | Done |
| I3 | Stack traces, SQL errors, or tokens in error responses or logs | M | M | `include-stacktrace: never`, central exception handler, log redaction of `Authorization` and PII fields | Done |
| I4 | Order flow leakage to insiders (front-running) | L | H | Least privilege on order data, access logging, surveillance controls owned by compliance | Accepted (compliance owns) |
| I5 | PII readable in DB snapshots or backups | L | H | Encryption at rest (KMS), field-level envelope encryption for tax id, snapshot sharing blocked by policy | Done |
| I6 | SSRF via any URL-accepting feature reaching metadata or internal endpoints | L | H | No URL inputs in this API; webhooks in `notification-service` go through `OutboundUrlPolicy`; IMDSv2 | Done |

### 5.5 Denial of service

| # | Threat | L | I | Mitigation | Status |
|---|---|---|---|---|---|
| D1 | Flood of order requests (bot or buggy client retry loop) | M | H | Edge rate limit per IP + per-customer token bucket (`RedisTokenBucketRateLimiter`), 429 + `Retry-After` | Done |
| D2 | Expensive queries (unbounded page size, wide date ranges) | M | M | `limit` capped at 200, required date bounds, query timeouts | Done |
| D3 | Slow dependency (pricing) exhausting threads | M | H | Timeouts, bulkhead, circuit breaker, fallback (see resilience part) | Done |
| D4 | Large or deeply nested JSON bodies | L | M | Max request size at gateway and server, Jackson stream read constraints (check the limits of your Jackson version) | Done |

### 5.6 Elevation of privilege

| # | Threat | L | I | Mitigation | Status |
|---|---|---|---|---|---|
| E1 | `VIEWER` on a joint/junior account places orders | M | H | `canTrade` vs `canView` role check in `AccountAccessGuard` | Done |
| E2 | Customer reaches admin/back-office functions (BFLA, API5:2023) | L | H | Back-office API is a separate service, separate audience, separate network path; `anyRequest().denyAll()` | Done |
| E3 | Container escape or over-privileged pod role | L | H | Non-root, read-only FS, dropped capabilities, per-service IAM role scoped to its own resources | Done |
| E4 | Unsafe deserialisation of Kafka payloads (polymorphic typing) | L | H | JSON with explicit types, no default typing, trusted packages limited, schema registry | Done |

## 6. Business-logic abuse cases (not covered by STRIDE checklists, often the most expensive)

| Abuse case | Mitigation |
|---|---|
| Double-submit / replayed request creates two orders | `Idempotency-Key` with DB unique constraint + `client_order_id` unique per account |
| Sell shares not yet settled / short selling where not permitted | Pre-trade check against available (not just total) position, reserved quantity on order acceptance |
| Buying beyond available cash by racing two orders | Reserve cash atomically when accepting the order (conditional update `WHERE available >= :amount`) |
| Cancel-after-fill race to dispute a trade | State machine guards: cancel only from `NEW/VALIDATED/ROUTED`; venue fill wins; audit both events |
| Spoofing/layering style manipulation by placing and cancelling many orders | Rate limits on order and cancel; surveillance feed to compliance |
| Fat-finger (quantity 10,000 instead of 100) | Price collars, max notional per order, confirmation for orders above thresholds |

## 7. Actions (tracked as tickets)

1. Enforce mTLS or IAM-authenticated calls between `order-service` and `execution-service` (S4).
2. Kafka ACLs per topic and principal; deny-by-default (T4).
3. Image signing + admission policy that rejects unsigned digests (T5).
4. Ship audit records to the separate, object-locked log archive; add hash chaining (R3).
5. Automated BOLA tests in CI for every endpoint with a path id (I1): generated from the OpenAPI spec.
6. Re-review this model when the "recurring investment plan" feature lands (new scheduler acting on behalf of users).

## 8. Did we do a good job?

- Each "Done" mitigation has a test or a config check that fails the build if removed.
- Pen test and DAST findings are mapped back to rows here; a finding with no row means the model missed something.
