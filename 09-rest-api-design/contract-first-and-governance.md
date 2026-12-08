# Contract-first with OpenAPI, contract testing, governance and documentation

> Contract: [`orders-api.yaml`](snippets/order-service/src/main/resources/openapi/orders-api.yaml) (OpenAPI 3.1.0,
> validated with `openapi-spec-validator`).

## 1. Contract-first vs code-first

| | Contract-first | Code-first (springdoc generates the spec from annotations) |
|---|---|---|
| Source of truth | The OpenAPI file | The Java code |
| Design review | Before implementation, by consumers (mobile, web, partners) | After the fact, often never |
| Parallel work | Consumers mock from the spec on day one | Consumers wait for a deployed service |
| Risk | Spec and code drift unless generated or validated | Accidental breaking changes from a refactor (renamed field, changed enum) |
| Effort | Learn OpenAPI well; configure generators | Low at start |

My position for a public/mobile API in a regulated product: **contract-first**, because the contract is the product and is
reviewed like one. For internal endpoints with a single consumer in the same team, code-first with springdoc plus a
**breaking-change check on the generated spec** is acceptable. Either way, the spec is versioned in Git and diffed in CI.

## 2. OpenAPI 3.1 in practice

What 3.1 changed vs 3.0 (worth knowing because tooling support differs):
- Schemas are **JSON Schema 2020-12**: `type: [string, "null"]` instead of `nullable: true`; `examples` arrays;
  `const`; `if/then/else` (used in the contract to require `limitPrice` only for LIMIT orders);
  `exclusiveMinimum` is a number, not a boolean.
- Top-level `webhooks` to describe callbacks you send (order events to partners).
- `info.summary`, `license.identifier`; `paths` is optional (a document can contain only components/webhooks).
- OpenAPI **3.2** was published in September 2025 (hierarchical tags, `QUERY` method, streaming/SSE media types with
  `itemSchema`, OAuth2 device flow, among others). Check generator and gateway support before adopting it; 3.1 support itself
  is still uneven in some generators.

What the Orders contract demonstrates:
- Reusable `parameters`, `headers`, `responses` and `schemas` (one `Problem` model for every error).
- Documented headers on responses (`Location`, `ETag`, `Retry-After`, `Idempotent-Replayed`), required request headers
  (`Idempotency-Key`, `If-Match`).
- Money/decimal formats with patterns, ISO 4217 currency, ISIN pattern, `date-time` timestamps.
- `additionalProperties: false` on requests (unknown fields rejected), **open** responses (clients must tolerate new
  fields), and an extensible enum for `OrderStatus` (`x-extensible-enum`, a vendor extension popularized by public API
  guidelines) so that adding `PENDING_CANCEL` is not a breaking change.
- OAuth2 security scheme with scopes per operation.
- Examples per request: they feed docs, mocks, and contract tests.

## 3. Code generation trade-offs

| Generate | Pros | Cons | Advice |
|---|---|---|---|
| Server interfaces + DTOs (openapi-generator `spring` with `interfaceOnly`) | Compiler enforces the contract; no drift | Generated DTOs are often clunky (mutable classes, `JsonNullable`, odd names); regeneration churn; 3.1 support varies | Generate interfaces + models into a separate module, implement the interface in a hand-written controller; keep domain types separate |
| Client SDKs for consumers | Fast integration, types for free | Closed enums and strict deserialization break on additive changes unless configured | Configure tolerant readers (ignore unknown properties, unknown enum fallback); version SDKs with the spec |
| Nothing; hand-write and **validate** | Idiomatic code (records, sealed types), full control | Need a check that code and spec match | Validate in tests: request/response validation against the spec (e.g. an OpenAPI validator in MockMvc tests) or diff the springdoc-generated spec against the contract in CI |

The snippets hand-write controller and DTOs (to show the HTTP mechanics clearly); in a real team I would either generate the
interfaces or add spec validation to the MockMvc tests, so drift fails the build.

## 4. Consumer-driven contract testing

Integration tests against a shared environment are slow and flaky; mocks written by the consumer can silently diverge from
the provider. Contract tests close the gap: the **consumer's expectations** are captured and **verified against the real
provider** in the provider's build.

```mermaid
sequenceDiagram
  participant MA as Consumer (mobile BFF) build
  participant B as Pact Broker
  participant OS as Provider (order-service) build
  MA->>MA: consumer test against Pact mock server
  MA->>B: publish pact (expected requests/responses)
  OS->>B: fetch pacts of all consumers
  OS->>OS: replay interactions against the real controller (provider states set up data)
  OS->>B: publish verification results
  MA->>B: can-i-deploy? (is my version compatible with what is in prod)
```

| | Pact | Spring Cloud Contract |
|---|---|---|
| Who writes the contract | Consumer, in its test code | Usually the provider (Groovy/YAML/Java DSL), consumers contribute via PRs |
| Artifacts | Pact files in a broker | Generated provider tests + WireMock stubs JAR for consumers |
| Polyglot | Yes (JS, Swift/Kotlin mobile, Go, JVM...) | JVM-centric (stubs usable via the stub runner elsewhere) |
| Best fit | Many independent consumers, mobile/web teams, real consumer-driven workflow | Spring-only ecosystem, provider-owned APIs, messaging contracts too |

What contract tests are **not**: functional tests of the provider's business logic. Keep them to the shape of interactions
that consumers rely on (fields read, status codes, headers like `Location`/`ETag`), so providers stay free to change
everything else. Also verify **messaging** contracts (Kafka events on `orders.v1`) the same way.

Bi-directional alternative: compare the consumer's pact with the provider's OpenAPI spec instead of replaying against the
provider; cheaper, weaker (the spec must be accurate).

## 5. API governance

Governance should be **automated rules plus light review**, not a committee that blocks releases.
- **Style guide** written once (naming, pagination, errors, money, dates, versioning, headers), encoded as **Spectral**
  (or similar) lint rules that run in CI on every spec change. Examples: operationId required, camelCase properties,
  every 4xx/5xx uses `Problem`, collection responses paginated, `Idempotency-Key` on creation POSTs, no numbers for money.
- **Breaking-change detection**: diff the spec against the last released version (oasdiff or similar); fail the build on
  breaking changes unless the major version changes.
- **Design review** for new APIs and major versions: a short async review by an API guild or platform team, focused on
  resource model and evolution, not on cosmetics (cosmetics are lint rules).
- **Inventory / catalog**: every API registered with owner, lifecycle state (beta, GA, deprecated, retired), consumers,
  data classification. Prevents "shadow" APIs (OWASP API9).
- **Lifecycle policy**: minimum deprecation period, required headers (Deprecation, Sunset), how consumers are notified.
- **Security baseline** enforced at the gateway: authentication required, TLS, rate limits, request size limits.
- **Metrics**: per API and consumer: traffic, errors, latency, usage of deprecated endpoints.

## 6. Documentation

- Generated reference docs from the spec (Redoc, Swagger UI, a developer portal) + **hand-written guides**: getting started,
  authentication, idempotency, pagination, errors, webhooks, rate limits, versioning and changelog.
- Every `type` URI of Problem Details should resolve to a page explaining the error and what to do.
- Runnable examples (the `.http` file, curl snippets, a Postman/Bruno collection) and a **sandbox** environment with a
  simulated market, so partners can test order flows without real money.
- Changelog per version with clear labels: added / deprecated / removed / fixed, dates, migration notes.

## 7. Interview soundbites

- "The spec is the product for API consumers; it is reviewed and linted before code, and diffed in CI for breaking changes."
- "Generated code at the boundary, hand-written domain behind it."
- "Contract tests verify what consumers actually use, against the real provider, before either side deploys."
