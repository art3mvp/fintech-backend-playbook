# API security for a broker's REST APIs

> Code: [`SecurityConfig`](snippets/order-service/src/main/java/com/acme/invest/order/config/SecurityConfig.java),
> [`AccountAccessPolicy`](snippets/order-service/src/main/java/com/acme/invest/order/api/AccountAccessPolicy.java),
> [`OrderController`](snippets/order-service/src/main/java/com/acme/invest/order/api/OrderController.java) (object checks),
> [`application.yml`](snippets/order-service/src/main/resources/application.yml) (issuer + audience),
> [`OrderControllerTest`](snippets/order-service/src/test/java/com/acme/invest/order/api/OrderControllerTest.java) (401/403/404 cases).

## 1. OAuth 2 and OIDC in brief

- **OAuth 2** is delegated **authorization**: a client application obtains an access token to call an API on behalf of a
  user (or itself). **OpenID Connect** adds **authentication** on top: an ID token telling the client who the user is.
  APIs consume **access tokens**; ID tokens are for the client, never send them to APIs as bearer credentials.
- Current guidance is RFC 9700, "Best Current Practice for OAuth 2.0 Security" (January 2025). OAuth 2.1 consolidates the
  same lessons but is still a draft; check its status before quoting it as a standard.

| Flow | Who | Use at Acme Invest |
|---|---|---|
| Authorization Code + **PKCE** | Users in mobile apps, SPAs, web apps | Customer app login. PKCE protects the code from interception on devices; required for public clients, recommended for all |
| Client Credentials | Machine to machine, no user | `order-service` calling `execution-service`; partner back-ends |
| Refresh token | Long sessions | With rotation and reuse detection for public clients; bound to the device where possible |
| Token exchange (RFC 8693) | Service needs a token for a downstream with narrower audience | BFF exchanging the user's token for one aimed at `order-service` |
| Implicit, Resource Owner Password | - | **Do not use** (deprecated by the security BCP) |

Typical topology: the mobile app talks to a BFF/gateway with the user's token; internal services receive either the
user's token (re-scoped, correct audience) or their own client-credentials token plus a trusted user context, never a
raw "userId" header that anyone inside the network could forge.

## 2. JWT validation (resource server side)

Spring Security's resource server does all of this when configured with `issuer-uri` and `audiences`; know what happens
underneath:
1. Parse the JWS; **allow-list algorithms** (e.g. RS256/ES256). Reject `none` and algorithm confusion (HS256 with the
   public key as secret).
2. Get the key by `kid` from the issuer's **JWKS**, cached, refreshed on unknown `kid` (key rotation), rate-limited.
3. Validate `iss` equals the expected issuer exactly.
4. Validate `aud` contains **this** API (`order-service`). Without it, a token minted for another API of the same issuer
   is accepted here (confused deputy).
5. Validate `exp`, `nbf` (small clock skew, e.g. 30-60 s).
6. Map `scope`/`scp` to authorities (`SCOPE_orders:write`) and custom claims (here `acme_accounts`).
Notes:
- JWTs are **not revocable** until they expire: keep access tokens short (minutes). For immediate revocation needs
  (stolen device) use opaque tokens with introspection at the gateway, or short JWTs plus revocation of refresh tokens.
- Do not put PII in JWTs: they are base64, not encrypted, and get logged.
- See RFC 9068 (JWT profile for access tokens) and RFC 8725 (JWT best current practices).

## 3. Scopes vs object authorization

```mermaid
flowchart LR
  T[Valid JWT] --> S{"scope orders:write?<br/>(filter chain)"}
  S -- no --> F403[403]
  S -- yes --> O{"caller owns account / order?<br/>(code, every request)"}
  O -- no --> F404[403 on account path / 404 on order id]
  O -- yes --> P{"business permission?<br/>(e.g. account not blocked, product eligibility)"}
  P -- no --> F422[422 with code]
  P -- yes --> OK[execute]
```

- **Scopes** are coarse, per client application: "this app may place orders". They are consented to, not entitlements.
- **Object-level authorization** (OWASP API1, BOLA): "this user may act on account ACC-1". It needs domain data, so it
  lives in the service, on every request that carries an id, including nested ids in bodies.
- **Function-level authorization** (API5, BFLA): admin or back-office endpoints (`/internal/orders/{id}/force-cancel`) must
  require different roles and ideally live on a separate API/host, not just an undocumented path.
- Return **404** for orders of other customers, so ids cannot be probed for existence. Use non-sequential ids.
- Entitlements sourcing: a claim in the token (simple, but stale until token refresh and size-limited) vs a lookup to an
  entitlement service with a short cache (fresh, one more dependency). For trading, account blocks must take effect fast:
  prefer the lookup, or short tokens.

## 4. mTLS

- **Inside the platform**: a service mesh (or AWS-native equivalents) gives mutual TLS between services: encryption plus
  workload identity, so "who is calling" is cryptographically known. Policies then say `order-service` may call
  `execution-service`, nothing else may.
- **Partners (B2B)**: client certificates per partner, often in addition to OAuth.
- **Certificate-bound access tokens** (RFC 8705): the token is valid only together with the client certificate it was
  issued to, so a leaked token cannot be replayed from elsewhere. DPoP (RFC 9449) achieves sender-constraining at the
  application layer when mTLS is impractical (mobile, browsers).
- Operational cost: certificate issuance, rotation, revocation. Automate it or do not do it.

## 5. Rate limiting and 429

- Where: at the gateway (per API key/client id, per user, per IP for unauthenticated endpoints), and in the service for
  business limits that need domain context (orders per minute per account).
- Algorithms: token bucket (allows bursts up to bucket size, steady refill rate; the usual choice), sliding window
  counters. Distributed limits need a shared store (Redis) or approximate per-node limits.
- Response: **429 Too Many Requests** + `Retry-After` (seconds) + a Problem Details body. Clients must back off.
- Advertising quota: the IETF `RateLimit` / `RateLimit-Policy` header fields are still an Internet-Draft
  (`draft-ietf-httpapi-ratelimit-headers`); many APIs use vendor `X-RateLimit-*` headers. Document whichever you emit.
- Different limits for expensive operations (search, statement generation) vs cheap ones (get order).
- Protect **sensitive business flows** (OWASP API6): e.g. automated rapid order placement/cancellation by a compromised
  account, sign-up bonus abuse, OTP brute force. Rate limits per flow, device fingerprinting, step-up authentication for
  risky actions (new payee, large withdrawal).

## 6. Input validation

- Validate at the edge of the service against the contract: types, formats (ISIN pattern, ISO currency), ranges, sizes,
  required fields; reject unknown properties (`fail-on-unknown-properties` / `additionalProperties: false`).
- Validate semantics in the domain (quantity multiples of lot size, price within tick size and price collars).
- Limit sizes everywhere: body (413), arrays, strings, page sizes, batch sizes, query complexity.
- Never build SQL, LDAP, shell or file paths from input; parametrized queries and allow-lists for sort/filter fields.
- Treat headers as input too (`X-Forwarded-*` only trusted from your own proxies; `server.forward-headers-strategy`).

## 7. OWASP API Security Top 10 (2023 edition, the current one) mapped to concrete mitigations

| # | Risk | What it looks like at a broker | Concrete mitigation in this design |
|---|---|---|---|
| API1:2023 | Broken Object Level Authorization | `GET /v1/orders/{id}` returns another customer's order | `AccountAccessPolicy` check on every id; 404 for foreign orders; UUIDs; tests asserting it |
| API2:2023 | Broken Authentication | Accepting tokens with wrong audience, long-lived tokens, weak login without MFA, OTP brute force | Spring resource server with `issuer-uri` + `audiences`; short-lived tokens; PKCE; MFA and lockouts at the identity provider; rate limit auth endpoints |
| API3:2023 | Broken Object Property Level Authorization | Client sets `status: FILLED` in a create; response exposes internal fields (risk flags, routing venue fees) | Request DTOs with only client-settable fields, reject unknown properties; explicit response DTOs, never serialize entities; merge patch allow-list |
| API4:2023 | Unrestricted Resource Consumption | `limit=100000`, huge bodies, expensive searches, SMS/OTP sending costs | Max page size, body size limits, timeouts, rate limits and quotas, per-operation cost limits |
| API5:2023 | Broken Function Level Authorization | Customer token calling back-office `force-cancel` | Separate admin API and audience, role checks, deny-by-default (`anyRequest().denyAll()`) |
| API6:2023 | Unrestricted Access to Sensitive Business Flows | Bots spamming order/cancel to manipulate, abuse of referral bonuses | Business rate limits per account, anomaly detection, step-up auth, device binding |
| API7:2023 | Server Side Request Forgery | A "webhook URL" or "import from URL" feature makes the server call internal metadata endpoints | Allow-list destinations, resolve and block private/link-local ranges, egress proxy, no redirects, IMDSv2 on AWS |
| API8:2023 | Security Misconfiguration | Verbose errors with stack traces, permissive CORS, missing TLS, default credentials, unnecessary HTTP methods | Problem Details without internals, `include-stacktrace: never`, explicit CORS, hardened gateway, config scanning |
| API9:2023 | Improper Inventory Management | Forgotten `/v0` or staging API with real data, undocumented endpoints | API catalog generated from OpenAPI, gateway as the only ingress, deprecation + sunset, decommissioning checklist |
| API10:2023 | Unsafe Consumption of APIs | Trusting data from a market-data vendor or partner blindly; following its redirects; no timeouts | Validate third-party responses like user input, TLS verification, timeouts, size limits, circuit breakers |

## 8. CORS

- CORS is a **browser** mechanism that relaxes the same-origin policy. It does not protect your API from curl, scripts or
  other servers. Your security comes from authentication and authorization, not from CORS.
- Only needed if a browser app on another origin calls the API directly. Mobile apps and server-to-server calls do not
  care. With a BFF on the same origin, you may not need CORS at all.
- If needed: explicit allow-list of origins (`https://app.acme-invest.example`), explicit methods and headers (include
  `Idempotency-Key`, `If-Match`), `Access-Control-Expose-Headers: ETag, Location, Retry-After` so JS can read them,
  reasonable `Access-Control-Max-Age` for preflight caching. Never reflect arbitrary `Origin`s, never `*` with credentials.
- Configure it once (Spring Security `.cors(...)` with a `CorsConfigurationSource` bean, or at the gateway), not both.

## 9. PII and sensitive data

- Data minimization: responses contain what the client needs. Order APIs do not need the customer's tax id.
- **No PII in URLs** (`/customers?email=...`): URLs land in access logs, proxies, browser history, analytics. Use POST
  search bodies or opaque ids.
- Log hygiene: structured logs with masking of names, emails, IBANs, document numbers; never log tokens or full bodies of
  sensitive endpoints. Error bodies must not echo sensitive input back.
- `Cache-Control: no-store` for responses with sensitive personal data; `private` at minimum for any per-user data.
- Encryption in transit (TLS 1.2+) and at rest; field-level encryption for the most sensitive attributes.
- Multi-country: data residency rules may dictate which region stores and processes a customer's data; the API layer
  must route accordingly, and logs/traces must respect the same boundaries.
- Audit trail: who did what to which order and when (regulatory requirement for brokers), separate from debug logs,
  immutable, with the authenticated subject and client id.

## 10. Interview soundbites

- "Scopes protect functions, entitlements protect objects. Most API breaches are the second one missing."
- "I validate `aud`; otherwise any token from the same identity provider works on my API."
- "CORS is not a security boundary for an API, it is a browser relaxation. I keep it narrow and explicit."
- "429 with Retry-After plus business-flow limits; not every abuse looks like high request volume."
