# Security review checklist (pull request / design review)

Use it as a prompt for thinking, not as a box-ticking exercise. A "no" is fine if the reason is written down.
Items reference OWASP Top 10:2025 (A01-A10) and OWASP API Security Top 10:2023 (API1-API10).

## 1. Authentication and authorisation

- [ ] Every new endpoint is covered by the `SecurityFilterChain` with an explicit rule; the default is `denyAll()`.
- [ ] The caller's identity comes from the verified token only (no `X-User-Id`, no `customerId` in body). (API2)
- [ ] Every path or body id that refers to a customer-owned object is ownership-checked (`@PreAuthorize` bean or scoped query). (API1, A01)
- [ ] Function-level checks: customer tokens cannot reach admin or back-office operations. (API5)
- [ ] There is a test that calls the endpoint with another customer's id and expects 403/404.
- [ ] JWT: algorithm pinned, issuer + audience + expiry validated, keys from JWKS, no tokens in URLs or logs.
- [ ] Service-to-service calls are authenticated (mTLS / IAM), not just "inside the VPC".

## 2. Input, output and data handling

- [ ] Request DTOs contain only client-controllable fields; unknown properties are rejected. (API3)
- [ ] Validation is allowlist-style with bounds: sizes, ranges, patterns, `@Digits` on `BigDecimal`.
- [ ] No string-built SQL/JPQL/LDAP/OS commands; identifiers (sort, column) go through an allowlist. (A05)
- [ ] Responses are explicit records; no entity serialised directly; no internal fields leaked. (API3)
- [ ] Pagination and query ranges are bounded; request body size limited. (API4)
- [ ] No polymorphic deserialisation from untrusted input (`@JsonTypeInfo(use = CLASS)`, default typing, Java serialisation). (A08)
- [ ] Any server-side fetch of a URL influenced by input goes through an allowlist/SSRF guard. (A01, API7)
- [ ] Data from partners and other services is validated as untrusted too. (API10)

## 3. Errors, logging and audit

- [ ] Errors return a generic problem response (RFC 9457 `application/problem+json`), no stack traces or SQL. (A10)
- [ ] Exceptions fail closed: a failing authorisation check or limiter denies unless a documented decision says fail open. (A10)
- [ ] Logs contain no secrets, tokens, full PANs, or unnecessary PII; structured fields are redacted. (A09)
- [ ] State-changing business actions are `@Audited` with actor, target, outcome; denials are audited. (A09)
- [ ] Security-relevant events produce metrics and alerts (spike of 401/403/429, BOLA probing pattern). (A09)

## 4. Secrets and cryptography

- [ ] No secret in code, config files, images, test fixtures or CI logs; secret scanning passes.
- [ ] Secrets come from Secrets Manager / Parameter Store via the workload's IAM role; rotation is possible without downtime.
- [ ] TLS everywhere, including inside the VPC and to the database (`sslmode=verify-full`).
- [ ] Sensitive fields use envelope encryption with an encryption context; no home-made crypto, no ECB, no static IVs. (A04)
- [ ] Passwords (if any) are hashed with a slow adaptive function (bcrypt/scrypt/Argon2), never encrypted. (A04)
- [ ] Random values for tokens/keys come from `SecureRandom`, not `Random` or `UUID` assumptions.

## 5. Privacy (GDPR)

- [ ] New personal data fields are justified (minimisation) and recorded in the data inventory.
- [ ] Retention is defined, and the deletion/anonymisation job covers the new data.
- [ ] PII never goes into Kafka keys, metric labels, log messages or URLs.
- [ ] Erasure strategy exists for immutable stores (events, backups): crypto-shredding or tokenisation.

## 6. Supply chain and build (A03, A08)

- [ ] New dependencies are justified, maintained, licence-checked; versions pinned (BOM / lockfile).
- [ ] SCA has no unresolved critical/high findings that are reachable; exceptions have an expiry date.
- [ ] SAST passes; new findings triaged, not suppressed wholesale.
- [ ] SBOM generated for the artefact; image built from a minimal, patched base; image signed.
- [ ] CI uses pinned actions/plugins (by digest/hash), least-privilege tokens, no long-lived cloud keys (OIDC federation).

## 7. Infrastructure and runtime (A02)

- [ ] IAM policy for the service is scoped to its own resources and actions; no `*` on actions or resources without a reason.
- [ ] Security groups / network policies allow only the required flows; databases not publicly reachable.
- [ ] Container runs as non-root, read-only FS, capabilities dropped; IMDSv2 enforced.
- [ ] Actuator endpoints other than health/info/prometheus are not exposed; management port not public.
- [ ] Security headers and CORS are deliberate (exact origins, no `*` with credentials) where a browser is a client.

## 8. Resilience overlaps with security

- [ ] Rate limits exist per customer for expensive or abusable operations; fail-open/closed decided. (API4, API6)
- [ ] Sensitive business flows have abuse controls (velocity limits, step-up auth, confirmation thresholds). (API6)
- [ ] Retries are only on idempotent operations or with idempotency keys (a retry must not become a double trade).
- [ ] The API inventory (OpenAPI spec, versions, environments) is updated; old versions have a retirement date. (API9)

## 9. Regulatory touchpoints (raise with compliance, do not decide alone)

- [ ] Does the change affect an important business service / critical function (DORA, UK operational resilience)?
- [ ] Does it add or change an ICT third-party provider (DORA register of information)?
- [ ] Does it touch card data (PCI DSS scope) or payment initiation (PSD2 SCA)?
- [ ] Does it change records that must be kept (MiFID II record-keeping) or personal data processing (GDPR / DPIA)?
