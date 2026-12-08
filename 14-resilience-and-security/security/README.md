# Security for financial backend services

## What you must be able to say

1. I threat-model with STRIDE on a data-flow diagram, focusing on trust boundaries and business-logic abuse, not just a checklist.
2. Authentication proves who is calling (OIDC/JWT for customers, mTLS or IAM for services); authorisation is checked on every object: "does this account belong to the caller?" is the bug that matters most (BOLA/IDOR).
3. I know the current OWASP Top 10 (2025) and API Security Top 10 (2023) and how each maps to concrete Spring controls: parameterised queries, explicit DTOs, safe deserialisation, SSRF guards, generic errors.
4. Secrets live in a secret manager with rotation; data is encrypted in transit and at rest with KMS envelope encryption; PII is minimised, and erasure in immutable stores is handled by crypto-shredding.
5. Security is a pipeline property (SAST, SCA, SBOM, signed artefacts, least-privilege IAM) and an audit property (who did what, tamper-evident), framed by DORA, GDPR, PCI DSS and PSD2 SCA as context.

---

## 1. Threat modelling with STRIDE

Threat modelling answers four questions: *What are we building? What can go wrong? What are we doing about it? Did we do a good job?* Do it at design time and whenever the design changes, as a team, in an hour, on a whiteboard.

| Letter | Threat | Violated property | Typical control |
|---|---|---|---|
| **S**poofing | Pretending to be another user or service | Authentication | OIDC + MFA, JWT validation, mTLS |
| **T**ampering | Modifying data, code or messages | Integrity | Input validation, signatures, ACLs, TLS, immutable artefacts |
| **R**epudiation | Denying having done something | Non-repudiation | Audit logs, strong auth, signed records |
| **I**nformation disclosure | Reading data you should not | Confidentiality | Authorisation, encryption, minimisation |
| **D**enial of service | Making the service unavailable | Availability | Rate limits, quotas, bulkheads, timeouts |
| **E**levation of privilege | Gaining rights you should not have | Authorisation | Least privilege, object/function-level checks |

Process: draw the data-flow diagram, mark trust boundaries, walk every element and flow through STRIDE, add **business-logic abuse cases** (double orders, racing two orders for the same cash, cancel-after-fill), rate each threat, and track mitigations as tickets with tests.

The worked example for the order API is in [`threat-model-order-api.md`](threat-model-order-api.md).

### Trust boundaries in Acme Invest

```mermaid
flowchart LR
  subgraph Internet["Untrusted: Internet"]
    U["Customer app<br/>(mobile / web)"]
    X["Attacker / bots"]
  end
  subgraph Edge["Boundary 1: edge"]
    W["WAF + CDN"]
    G["API gateway / ALB<br/>TLS, per-IP limits"]
  end
  subgraph Workloads["Boundary 2: private VPC, trading workloads"]
    O["order-service<br/>validates JWT, ownership"]
    PS["portfolio-service"]
    PR["pricing-service"]
    EX["execution-service"]
    KF[["Kafka (MSK)<br/>ACLs per topic"]]
    DB[("Aurora<br/>encrypted, IAM auth")]
  end
  subgraph Sec["Boundary 3: security services (separate account for audit)"]
    KMS["KMS"]
    SM["Secrets Manager"]
    AUD[("Audit archive<br/>object lock")]
  end
  subgraph Ext["Boundary 4: external parties"]
    IDP["Identity provider"]
    VEN["Market venue / broker"]
    PSP["Payment provider (card tokens)"]
  end

  U -->|"HTTPS + Bearer token"| W --> G -->|"TLS"| O
  X -.-> W
  U -->|"OIDC + MFA"| IDP
  O -->|"mTLS"| PR
  O -->|"TLS"| DB
  O -->|"TLS + IAM"| KF
  KF --> PS
  KF --> EX
  EX -->|"private link"| VEN
  O -->|"IAM role"| KMS
  O -->|"IAM role"| SM
  O -->|"audit events"| AUD
  PS -->|"tokens only, never PANs"| PSP
```

At **every** boundary crossing: authenticate, authorise, validate input, encrypt the channel, and log. "It is inside the VPC" is not authentication (zero trust).

---

## 2. Authentication and authorisation

### OAuth 2.0 and OpenID Connect, in the shapes you will meet

- **OAuth 2.0** is delegated **authorisation**: a client obtains an access token to call an API. **OIDC** adds **authentication** on top: an ID token that says who the user is.
- **Customer apps**: Authorization Code flow with **PKCE** (the mobile app is a public client and cannot keep a secret). Implicit flow and resource-owner password flow are obsolete for new systems.
- **Service-to-service with OAuth**: Client Credentials flow, a token per calling service with narrow scopes.
- **Access token** (short-lived, minutes; sent to APIs) vs **ID token** (for the client, about the login; never send it to APIs as an access token) vs **refresh token** (long-lived, stored securely, rotated on every use so theft is detectable).
- Browser apps: prefer a **backend-for-frontend** holding tokens server-side with an HttpOnly, Secure, SameSite cookie, over tokens in `localStorage` (readable by any XSS). If cookies are used, CSRF protection is required again.

### JWT pitfalls (and the fix in [`SecurityConfig`](snippets/src/main/java/com/acme/invest/security/SecurityConfig.java))

| Pitfall | Fix |
|---|---|
| Accepting `alg: none` or letting the token choose the algorithm (RS256 → HS256 confusion, verifying an HMAC with the public key as secret) | Pin the algorithm in the decoder (`jwsAlgorithm(RS256)`) |
| Not validating `iss`, `aud`, `exp`/`nbf` | `JwtValidators.createDefaultWithIssuer` + an audience validator |
| Trusting `jku`/`x5u`/`kid` headers to fetch keys from attacker URLs | Keys only from the configured JWKS URI |
| Decoding without verifying ("just read the claims") | Only use claims from the verified `Jwt` object |
| Long-lived access tokens with no revocation | Minutes-long access tokens + refresh rotation; for high-risk actions, introspection or step-up |
| Sensitive data in claims | A JWT is only base64-encoded, not encrypted: put identifiers, not PII |
| Tokens in URLs or logs | Only in the `Authorization` header; redact it in access logs |

Trade-off to articulate: self-contained JWTs avoid a call to the IdP on every request (scalable, resilient) but **cannot be revoked before expiry**; opaque tokens with introspection are revocable but add a runtime dependency. Short lifetimes are the usual middle ground.

### Service-to-service authentication

- **mTLS**: both sides present certificates; with a service mesh (or SPIFFE-style workload identities) certificates are issued and rotated automatically. Strong, transparent to app code; authorisation policies ("only order-service may call execution-service") live in the mesh.
- **AWS IAM**: services call AWS-native or IAM-protected endpoints with SigV4 using their workload role (EKS Pod Identity / IRSA, ECS task roles, Lambda execution roles). No static keys anywhere.
- **OAuth client credentials**: portable, carries scopes, works across clouds and partners.
- Any of these beats "trusted because it is on the internal network". Combine with network policies so that even a compromised pod can only reach what it needs.

### Least privilege

- Per-service IAM role scoped to **its own** resources and actions (see [`order-service-kms-policy.json`](snippets/iam/order-service-kms-policy.json): KMS use restricted by encryption context; secrets restricted by path).
- Per-service DB users: `order-service` cannot read `portfolio-service` tables; the audit table is INSERT-only for the app role.
- Kafka ACLs: only `order-service` may write `orders.v1`.
- Humans: no standing production write access; just-in-time, approved, recorded break-glass access.
- Token scopes: `orders:read` vs `orders:write`; a read-only app integration never gets write scope.

### BOLA / IDOR: the most important API bug

Broken Object Level Authorisation (API1:2023): the endpoint checks that the caller is authenticated and has the right *scope*, but not that **this object belongs to them**. Customer A calls `GET /v1/accounts/{B's accountId}/orders` with a valid token and gets B's orders.

Controls in this repo:

- [`AccountAccessGuard`](snippets/src/main/java/com/acme/invest/security/AccountAccessGuard.java) (`@accountAccess`): one indexed lookup in `account_holders` by `(account_id, customer_id = token.sub, role)`, supporting joint accounts and viewer vs trader roles.
- [`OrderController`](snippets/src/main/java/com/acme/invest/order/api/OrderController.java): `@PreAuthorize("@accountAccess.canTrade(authentication, #accountId)")` on every endpoint, and repository queries scoped by `account_id` too (defence in depth: `WHERE order_id = ? AND account_id = ?`).
- Tests that call every endpoint with a foreign account id and expect 403/404 (generate them from the OpenAPI spec so a new endpoint cannot skip them).
- Unpredictable ids (UUIDs) **reduce** enumeration but are **not** authorisation.
- 403 vs 404: returning 404 for objects the caller may not see avoids confirming that they exist; 403 is simpler to debug. Pick one consistently; for account ids, many APIs return 404.

**Function-level** authorisation (API5:2023, BFLA) is the sibling bug: a customer token reaching an admin function. Keep back-office APIs on a separate service, audience and network path, and end the filter chain with `anyRequest().denyAll()`.

---

## 3. OWASP Top 10:2025 with Java / Spring mitigations

The 2025 edition (eighth installment) added *Software Supply Chain Failures* and *Mishandling of Exceptional Conditions*, folded SSRF into Broken Access Control, and moved Security Misconfiguration up to #2.

| ID | Category | What it looks like in a Spring broker | Mitigations |
|---|---|---|---|
| A01:2025 | Broken Access Control (incl. SSRF) | BOLA on `accountId`; missing `@PreAuthorize` on a new endpoint; webhook URL hitting `169.254.169.254` | Deny-by-default filter chain, ownership checks, scoped queries, [`OutboundUrlPolicy`](snippets/src/main/java/com/acme/invest/outbound/OutboundUrlPolicy.java), IMDSv2 |
| A02:2025 | Security Misconfiguration | Actuator `env`/`heapdump` exposed; CORS `*` with credentials; debug logging in prod; default credentials | Expose only health/info/prometheus on a separate port, explicit CORS, hardened config profiles, config scanning (IaC checks) |
| A03:2025 | Software Supply Chain Failures | Vulnerable `jackson-databind`/`snakeyaml` version; malicious package; compromised CI action | SCA, pinned versions via BOM, SBOM, signed images, pinned CI actions, provenance |
| A04:2025 | Cryptographic Failures | Plain HTTP inside VPC; PII unencrypted in DB dumps; `AES/ECB`; MD5 password hashes | TLS everywhere, KMS at rest, AES-GCM envelope encryption, Argon2/bcrypt for passwords |
| A05:2025 | Injection | String-built SQL/JPQL, `ORDER BY` from request, log injection (CRLF), OS command | Bound parameters, allowlisted identifiers ([`OrderSearchRepository`](snippets/src/main/java/com/acme/invest/order/persistence/OrderSearchRepository.java)), structured logging |
| A06:2025 | Insecure Design | No limits on order notional; cash reservation race; no step-up for changing withdrawal account | Threat modelling, abuse cases, business invariants enforced in the domain and DB |
| A07:2025 | Authentication Failures | Credential stuffing; long-lived tokens; no MFA; JWT validation gaps | IdP with MFA, rate limits on login, short tokens, strict JWT validation |
| A08:2025 | Software or Data Integrity Failures | Unsigned artefacts; untrusted deserialisation; accepting unsigned webhooks | Signed artefacts and verification at deploy, no polymorphic deserialisation of input, HMAC-signed webhooks |
| A09:2025 | Security Logging & Alerting Failures | No record of who cancelled an order; nobody alerted on 10,000 403s | [`AuditLogAspect`](snippets/src/main/java/com/acme/invest/audit/AuditLogAspect.java), alerts on auth failures, BOLA probing, rate-limit spikes |
| A10:2025 | Mishandling of Exceptional Conditions | Authorisation check throws and the code falls through to "allow"; stack traces returned; limiter fails open by accident | Fail closed by default, central `@ControllerAdvice` returning RFC 9457 problem details, explicit fail-open decisions |

## 4. OWASP API Security Top 10:2023 (latest edition)

| ID | Risk | Acme Invest example | Control |
|---|---|---|---|
| API1 | Broken Object Level Authorization | Read/cancel another customer's order | `@accountAccess` + scoped queries + BOLA tests |
| API2 | Broken Authentication | Weak JWT validation, no login throttling | Strict decoder, IdP MFA, rate limits |
| API3 | Broken Object Property Level Authorization | Client sets `status`, response leaks internal fields | Explicit request/response records, reject unknown fields |
| API4 | Unrestricted Resource Consumption | `limit=1000000`, huge bodies, unbounded exports | Bounded pagination, body size limits, per-customer token bucket, timeouts |
| API5 | Broken Function Level Authorization | Customer calls `/admin/positions/adjust` | Separate back-office service/audience, deny-by-default |
| API6 | Unrestricted Access to Sensitive Business Flows | Bots sniping IPO allocations, scripted order spam, mass account creation | Velocity limits per customer and device, step-up auth, bot detection at edge |
| API7 | Server Side Request Forgery | Partner-registered callback URL pointing to internal endpoints | Allowlist, resolve-and-pin, block private ranges, egress controls |
| API8 | Security Misconfiguration | Verbose errors, open actuator, permissive CORS | Hardened defaults, config checks in CI |
| API9 | Improper Inventory Management | Forgotten `/v0` endpoint without ownership checks still deployed | OpenAPI as source of truth, gateway only routes declared routes, retirement dates |
| API10 | Unsafe Consumption of APIs | Trusting a market-data partner's payload (oversized, malformed, malicious) | Validate third-party responses like user input, timeouts, size limits, TLS verification |

---

## 5. Injection, deserialisation, SSRF, mass assignment

### Injection

- **SQL/JPQL**: values always bound (`?`, `:name`, Spring Data method queries, Criteria API). Identifiers cannot be bound, so use an allowlist map from API names to SQL fragments. See the vulnerable vs fixed pair in [`OrderSearchRepository`](snippets/src/main/java/com/acme/invest/order/persistence/OrderSearchRepository.java).
- **Log injection**: user-controlled strings with `\r\n` can forge log lines. Use structured (JSON) logging, which escapes values.
- **OS command / expression injection**: never pass input to `Runtime.exec`, SpEL `parseExpression`, or template engines as code.
- **Validation is defence in depth, not the fix**: [`PlaceOrderRequest`](snippets/src/main/java/com/acme/invest/order/api/PlaceOrderRequest.java) shows allowlist validation (ISIN pattern, bounded `BigDecimal`, cross-field rule), but queries must be safe even with unvalidated input.

### Insecure deserialisation

- **Never** use Java native serialisation (`ObjectInputStream`) on untrusted data: gadget chains in the classpath give remote code execution. If legacy code must, use a JEP 290 deserialisation filter.
- **Jackson**: do not enable default typing (`activateDefaultTyping`) or `@JsonTypeInfo(use = Id.CLASS)` on types bound from input; these let the payload choose the class to instantiate. Use `Id.NAME` with an explicit, closed set of subtypes (sealed interfaces map nicely).
- **Kafka**: Spring Kafka's `JsonDeserializer` uses type headers; restrict `spring.json.trusted.packages` to your own event package (never `*`), or use Avro/Protobuf with a schema registry.
- **YAML**: SnakeYAML's general constructor can instantiate arbitrary types; load untrusted YAML only with safe constructors (current SnakeYAML versions changed defaults, keep it updated).

### SSRF

Any feature where the server fetches a URL influenced by input: webhooks, "import from URL", PDF rendering of user HTML, OIDC discovery URLs from tenant config. Controls in [`OutboundUrlPolicy`](snippets/src/main/java/com/acme/invest/outbound/OutboundUrlPolicy.java): https only, no credentials in URL, host allowlist when possible, **resolve and check every IP**, pin the validated IP (DNS rebinding), no redirects. Then infrastructure: egress proxy, security groups that cannot reach internal ranges, **IMDSv2 with hop limit 1**.

### Mass assignment

Binding the request straight onto an entity lets the client set fields it should never control (`status=FILLED`, `feeAmount=0`, `accountId`). Use dedicated request records with only client-controllable fields, map explicitly to the domain, and set `spring.jackson.deserialization.fail-on-unknown-properties: true` ([`application-security.yml`](snippets/src/main/resources/application-security.yml)) so unexpected fields are rejected rather than silently ignored.

---

## 6. Secrets management and rotation

- **Where**: AWS Secrets Manager (rotation, cross-account, versioning) or SSM Parameter Store SecureString (simpler, cheaper). Never in Git, images, plain environment variables in task definitions, or CI logs.
- **How the app gets them**: the workload's IAM role reads them at startup (`spring.config.import: aws-secretsmanager:...` with Spring Cloud AWS), validated with `@ConfigurationProperties` + `@Validated` to fail fast ([`PartnerApiProperties`](snippets/src/main/java/com/acme/invest/config/PartnerApiProperties.java)). Override `toString()` on records that hold secrets.
- **Prefer no secret at all**: IAM database authentication, IAM roles for AWS APIs, OIDC federation from CI to AWS instead of stored access keys.
- **Rotation without downtime**: the dual-credential pattern. Create the new credential, let both be valid, roll consumers (reload or restart), then revoke the old one. Secrets Manager rotation for RDS follows this idea; for partner API keys, ask the partner for two active keys.
- **Detection**: secret scanning in pre-commit and CI; on a leak, **rotate first**, then clean history (a leaked secret is compromised forever, even after deletion).

---

## 7. Encryption, hashing and tokenisation

### In transit

TLS 1.2 minimum, TLS 1.3 preferred, everywhere: client → edge, edge → service (re-encrypt after the load balancer), service → service (mTLS), service → DB (`sslmode=verify-full` verifies the server certificate and hostname), service → Kafka.

### At rest

- Storage-level encryption with KMS keys for Aurora, DynamoDB, S3, EBS, MSK, backups and snapshots. Protects against lost disks and misplaced snapshots, **not** against someone with DB access.
- **Field-level encryption** for the most sensitive fields (tax id, bank account number) protects against DB dumps, over-broad read access and logs.

### KMS and envelope encryption

KMS keys never leave KMS; you ask KMS for a **data key**, encrypt locally with it, and store the data key **encrypted** next to the data. To decrypt, KMS decrypts the data key (IAM-checked, CloudTrail-logged). Why: KMS `Encrypt` handles only small payloads (4096 bytes for symmetric keys), every call is a network round trip with quotas and cost, and bulk crypto belongs locally. The **encryption context** binds non-secret metadata (account id, purpose) to the ciphertext, shows up in CloudTrail and can be required by IAM policy. Implementation: [`EnvelopeEncryptionService`](snippets/src/main/java/com/acme/invest/crypto/EnvelopeEncryptionService.java) (AES-256-GCM, random 96-bit IV, context as AAD). In production, the AWS Encryption SDK packages the same idea with data-key caching.

Key rotation: KMS automatic rotation creates new key material but keeps the old material for decryption, so existing ciphertexts keep working; re-encrypting old data is a separate, deliberate job.

### Hashing vs encryption vs encoding vs tokenisation

| Technique | Reversible? | Key? | Use it for | Do not use it for |
|---|---|---|---|---|
| Encoding (Base64) | Yes, by anyone | No | Transport format | Anything secret |
| Encryption (AES-GCM) | Yes, with the key | Yes | Data you must read back (tax id) | Passwords |
| Hash (SHA-256) | No | No | Integrity, request digests, dedup | Low-entropy data (emails, ISINs, card numbers: brute-forceable) |
| Keyed hash / HMAC | No | Yes | Message authentication (webhook signatures), searchable pseudonyms | Passwords |
| Password hash (Argon2id, bcrypt, scrypt) | No, and deliberately slow + salted | No | Passwords, PINs | Anything you must read back |
| Tokenisation | Only via the token vault | Vault access | Card numbers (PSP token), national ids: systems hold a token, only the vault holds the value | When many systems need the real value |

### Tokenisation in a broker

Card numbers: the PSP returns a token; Acme never sees the PAN, so most services are outside PCI DSS scope. National ids/IBANs: a small vault service stores the encrypted value and returns a token; other services and events carry only the token.

---

## 8. PII and GDPR basics

- **Minimisation**: collect only what a purpose needs; do not copy PII into every service "just in case". Events reference `customerId`, not names and addresses.
- **Purpose and retention**: each data category has a retention period and a deletion/anonymisation job. Regulatory records (orders, trades, KYC evidence) have legally mandated retention, which is a valid reason to keep them even after an erasure request.
- **Right to erasure vs immutable logs and events**: Kafka topics with long retention, event-sourced stores, backups and audit logs cannot be edited in place. Options:
  1. **Keep PII out** of immutable stores (reference ids only), so there is nothing to erase there.
  2. **Crypto-shredding**: encrypt each customer's PII with a **per-customer data key**; to erase, delete that key. Every copy (events, backups, replicas) becomes unreadable at once. The per-customer key table itself must be the one place you truly delete from, and you must ensure no plaintext copies exist elsewhere (caches, search indexes, logs).
  3. **Compacted topics with tombstones** for current-state topics keyed by customer (eventual deletion after compaction), plus expiry for backups.
- **Logs**: no PII or secrets in logs, metrics labels, traces or URLs; redact by default.
- **Breach readiness**: data inventory + audit logs to answer "whose data, which fields, since when"; the GDPR notification clock is short (see [`regulatory-context.md`](regulatory-context.md)).

---

## 9. Audit logging and non-repudiation

- **Application logs** are for engineers (debugging, can be sampled and expire quickly). **Audit logs** are evidence: complete, retained for the regulatory period, tamper-evident, access-controlled separately.
- Record per business action: actor (subject), on-behalf-of (OAuth client, employee acting for a customer), action, target ids, timestamp, source IP/device, outcome (success, failure, **denied**), correlation id, and optionally a digest of the request. Not the PII payload.
- Implementation: [`@Audited`](snippets/src/main/java/com/acme/invest/audit/Audited.java) + [`AuditLogAspect`](snippets/src/main/java/com/acme/invest/audit/AuditLogAspect.java) + [`AuditSink`](snippets/src/main/java/com/acme/invest/audit/AuditSink.java). For state changes, write the audit row in the same transaction as the change (audit outbox) so it cannot be lost.
- **Tamper evidence**: INSERT-only DB grants, shipping to a separate AWS account into S3 with Object Lock, hash chaining (each record includes the hash of the previous), CloudTrail for infrastructure actions.
- **Non-repudiation** means the actor cannot credibly deny the action: strong authentication (MFA/SCA) at the time of the action, the audit record linking the action to that authenticated session, and integrity protection of the record. For the strongest form (e.g. instructions from institutional clients), digital signatures over the request.

---

## 10. Secure SDLC and supply chain

| Practice | What it catches | Tooling examples |
|---|---|---|
| Threat modelling | Design flaws (A06) | Whiteboard + the model doc |
| SAST (static analysis) | Injection patterns, unsafe APIs, hard-coded secrets | CodeQL, Semgrep, SonarQube, SpotBugs + Find Security Bugs |
| Secret scanning | Committed credentials | Gitleaks, GitHub secret scanning, pre-commit hooks |
| SCA (dependency analysis) | Known-vulnerable libraries (A03) | OWASP Dependency-Check, Snyk, Dependabot/Renovate alerts |
| SBOM | "Are we affected by CVE-X?" answered in minutes | CycloneDX or SPDX generated at build (e.g. `cyclonedx-maven-plugin`) |
| Dependency updates | Staying patchable | Renovate/Dependabot with automated tests, Spring Boot BOM upgrades |
| Container image scanning | OS package CVEs in base images | Trivy, Grype, ECR scanning |
| DAST | Runtime issues: headers, auth bypass, injection in a deployed env | OWASP ZAP, Burp in staging |
| IaC scanning | Public buckets, `*` IAM, open security groups (A02) | Checkov, tfsec, cfn-nag |
| Signed artefacts + provenance | Tampered builds (A08) | Sigstore cosign signatures, SLSA provenance, admission policy verifying signatures |
| Pipeline hardening | Compromised CI (A03) | Pinned actions by hash, least-privilege tokens, OIDC to cloud, protected branches, two-person review |
| Pen tests / bug bounty | What everything above missed | Periodic external tests, mapped back to the threat model |

Prioritise findings by **reachability and exposure** (is the vulnerable function called, is the service internet-facing), not by raw CVSS alone, and give exceptions an expiry date.

---

## 11. Container and cloud basics

- **IAM**: one role per workload (EKS Pod Identity / IRSA, ECS task role, Lambda execution role); no access keys on hosts; permission boundaries and organisation SCPs to cap what any role can do; separate AWS accounts per environment and for security/audit/log archive.
- **Network segmentation**: public subnets only for load balancers; workloads and databases in private subnets; security groups referencing other security groups (least connectivity); VPC endpoints / PrivateLink for AWS services and partners instead of internet egress; Kubernetes NetworkPolicies so only `order-service` can reach `execution-service`.
- **Instance metadata**: IMDSv2 required, hop limit 1 for containers, so SSRF cannot read node credentials.
- **Containers**: minimal base image (distroless or slim JRE), non-root user, read-only root filesystem, all capabilities dropped, no privilege escalation, resource limits; images referenced **by digest** ([`order-service-deployment.yaml`](../resilience/snippets/deploy/order-service-deployment.yaml)).
- **Detection**: CloudTrail in all regions to a locked bucket, GuardDuty-style threat detection, config rules for drift.

---

## 12. Regulatory context (headline only, not legal advice)

Summarised in [`regulatory-context.md`](regulatory-context.md): **DORA** (EU, applies from 17 January 2025: ICT risk, incident reporting, resilience testing, third-party risk), the **UK operational resilience** regime (important business services and impact tolerances, deadline 31 March 2025), **PCI DSS v4.x** when card data is involved (future-dated requirements effective 31 March 2025), **PSD2 SCA** for payments (two independent factors, dynamic linking; PSD3/PSR agreed provisionally in November 2025), **GDPR**, and **MiFID II** record-keeping.

Security review prompts: [`security-review-checklist.md`](security-review-checklist.md).

---

## Common mistakes / red flags

- "The gateway validates the token, so services do not need to." (Anything inside that can reach the service bypasses it.)
- Checking scopes/roles but not **object ownership**; trusting `customerId` from a header or the body.
- Accepting the algorithm from the JWT header; not validating audience.
- Binding requests to JPA entities; ignoring unknown JSON fields silently.
- Concatenating `sort` or `filter` into SQL "because it was validated".
- Polymorphic Jackson typing or `trusted.packages=*` on Kafka consumers.
- Secrets in `application.yml`, env vars in task definitions, or `toString()` of a config record in logs.
- Encrypting passwords instead of hashing them; SHA-256 of low-entropy identifiers called "anonymisation".
- PII inside Kafka events with infinite retention and no erasure strategy.
- Audit logs in the same mutable table, written fire-and-forget, readable and editable by the app's admin role.
- `*` in IAM actions/resources; databases reachable from the internet; IMDSv1.
- Treating CVSS as priority without reachability; suppressing SCA findings forever.

---

## Interview questions (security)

1. **What is BOLA and how do you prevent it in Spring?** An authenticated caller accesses an object that is not theirs by changing an id. Check ownership on every object access (`@PreAuthorize` with a bean that looks up `account_holders` by token subject), scope queries by owner, and test with foreign ids.
2. **How do you validate a JWT properly?** Verify the signature with keys from the IdP's JWKS, pin the algorithm, check `iss`, `aud`, `exp`/`nbf` with small skew, and only then read claims. Short lifetimes because JWTs cannot be revoked easily.
3. **How do services authenticate to each other?** mTLS via a mesh with workload identities, IAM/SigV4 on AWS, or OAuth client credentials; plus network policies. Never "trusted because internal".
4. **Walk me through STRIDE for the order API.** Spoofing: stolen tokens → MFA, strict JWT. Tampering: mass assignment, injection → DTOs, bound params. Repudiation: audit with actor/outcome. Disclosure: BOLA, PII in logs. DoS: rate limits, bounded queries. EoP: viewer placing orders, admin functions. Plus business abuse: duplicate orders, racing cash.
5. **What changed in OWASP Top 10:2025?** Two new categories, Software Supply Chain Failures (A03) and Mishandling of Exceptional Conditions (A10); SSRF merged into Broken Access Control (still #1); Security Misconfiguration up to #2.
6. **How do you prevent SQL injection when the client chooses the sort column?** Values are bound; identifiers cannot be, so map allowed API sort names to SQL fragments you wrote; reject anything else.
7. **Why is Jackson default typing dangerous?** It lets the payload choose the Java class to instantiate, enabling gadget-chain attacks. Use explicit subtypes (`Id.NAME`, closed set), and restrict Kafka trusted packages.
8. **Explain envelope encryption and why KMS works that way.** KMS generates a data key; you encrypt locally with it and store it encrypted next to the data. Keeps the master key inside KMS, avoids payload limits and per-request latency/cost, and every decrypt is IAM-checked and logged. Encryption context binds metadata and enables policy conditions.
9. **Hashing vs encryption vs tokenisation?** Hashing is one-way (integrity; passwords need slow salted hashes), encryption is reversible with a key (data you must read), tokenisation replaces the value with a reference held by a vault (reduces scope, e.g. PCI).
10. **How do you honour GDPR erasure when events are immutable?** Keep PII out of events; where unavoidable, crypto-shred with per-customer keys; compacted topics with tombstones; and regulatory retention as a documented legal-obligation exception.
11. **How do you manage and rotate secrets?** Secrets Manager accessed by the workload's IAM role, fail-fast loading, never logged, dual-credential rotation without downtime, and remove secrets entirely where IAM auth is possible.
12. **What makes an audit log trustworthy?** Complete (written transactionally with the change), includes denials, append-only and stored separately with object lock and hash chaining, access-controlled separately from operators of the app.
13. **SAST vs DAST vs SCA vs SBOM?** SAST reads code, DAST attacks a running app, SCA flags vulnerable dependencies, SBOM is the inventory that lets you answer "are we affected?" quickly. Plus signing and provenance for supply-chain integrity.
14. **How would you defend a webhook feature against SSRF?** Allowlist where possible; https only; resolve DNS, reject private/link-local ranges, pin the IP, no redirects; egress proxy; IMDSv2 with hop limit 1.
15. **Which regulations would you expect to influence a broker's backend in the EU/UK?** DORA (ICT risk, incidents, testing, third parties), UK operational resilience, GDPR, MiFID II record-keeping, PCI DSS if card data is touched, PSD2 SCA around payments. As an engineer I design for provability and involve compliance.

## Explain it in 60 seconds

"I start from a threat model: a data-flow diagram of the order API, trust boundaries, STRIDE on every flow, plus business abuse like duplicate orders and cash races. Customers authenticate with OIDC and MFA; every service validates the JWT itself with a pinned algorithm, issuer and audience, and services authenticate to each other with mTLS or IAM. The bug that matters most in APIs is BOLA, so every endpoint checks that the account belongs to the caller and every query is scoped by owner. I map the OWASP Top 10 and API Top 10 to concrete controls: bound parameters, explicit DTOs, no polymorphic deserialisation, SSRF guards, generic errors that fail closed. Secrets come from Secrets Manager via IAM and rotate; sensitive fields use KMS envelope encryption; PII stays out of events, and crypto-shredding handles erasure. Every business action is audited in a tamper-evident store, and the pipeline enforces SAST, SCA, SBOM and signed images, all within DORA, GDPR and PCI/PSD2 context."
