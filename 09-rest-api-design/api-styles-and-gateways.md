# REST vs gRPC vs GraphQL vs async messaging vs webhooks; BFF; API gateway

## 1. Decision table

| Criterion | REST/HTTP+JSON | gRPC | GraphQL | Async messaging (Kafka) | Webhooks |
|---|---|---|---|---|---|
| Interaction | Request/response, resource-oriented | Request/response + streaming (uni/bi-directional), RPC-oriented | Client-specified queries over a typed graph; mutations; subscriptions | Fire-and-forget events/commands, pub/sub, replayable log | Server-to-server HTTP callback when an event happens |
| Coupling | Medium (sync, but standard semantics) | Higher (shared `.proto`, sync) | Medium (schema), clients choose fields | Lowest (temporal + spatial decoupling) | Low-medium (receiver must be up, or retries) |
| Contract | OpenAPI | Protobuf (strict, compact, code generated) | GraphQL SDL | Avro/Protobuf/JSON Schema + schema registry | OpenAPI `webhooks` / event catalog |
| Performance | Good; text JSON, HTTP/1.1 or 2 | Very good: binary, HTTP/2 multiplexing, streaming | Variable: one round trip but resolvers can fan out (N+1) | High throughput, latency in ms, not for user-facing request/response | Depends on receivers |
| Caching | Native HTTP caching (ETag, CDN) | No HTTP caching | Hard (POST to one endpoint); needs persisted queries or app-level caching | N/A | N/A |
| Browser / mobile | Universal | Needs gRPC-Web or a proxy; fine on native mobile with libraries | Excellent for rich UIs | No (through a backend) | No (server-to-server) |
| Tooling / debugging | curl, browser, every gateway and WAF | Needs grpcurl and proto files; less visible to generic proxies | Good IDE tooling; security and cost limits are your job | Consumer lag dashboards, replay tools | Delivery logs, redelivery endpoints |
| Errors / retries | Status codes, Problem Details, idempotency keys | Rich status codes, deadlines built in | Partial success with `errors` array, HTTP 200 most of the time | At-least-once; consumers idempotent; DLQs | At-least-once; receivers dedupe by event id; signatures |
| Acme Invest use | Public Orders API, mobile/web, partners | Internal low-latency calls with strict schemas, e.g. a hot pricing lookup path, if measurements justify it | Optional: a portfolio dashboard aggregating positions, prices, orders, news | `orders.v1`, `executions.v1`, `positions.v1`, `prices.v1` between services | Notify B2B partners (wealth managers) of fills and cancellations |

Rules of thumb:
- **Commands that need an immediate answer** (place order: accepted or rejected, with an id): synchronous request/response.
- **Facts that others react to** (order filled -> update positions, notify user): events. Do not make `order-service`
  call `portfolio-service` and `notification-service` synchronously in the fill path; publish `executions.v1` and let them
  consume. Use the outbox pattern so the DB write and the event are consistent.
- **Many different client views over the same data**: GraphQL or BFFs. GraphQL needs query cost limits, depth limits,
  persisted queries, field-level authorization, and DataLoader-style batching to avoid N+1.
- **gRPC** when latency and payload size matter between services you own, both sides are in languages with good support,
  and you want deadlines and streaming. Not for public APIs consumed by unknown clients.
- **Webhooks** for external parties that cannot consume your Kafka. Treat them as a product: signatures, retries with
  backoff, a delivery log, re-delivery, an event list endpoint for reconciliation, versioned payloads.
- Mixing is normal: REST at the edge, events inside, maybe gRPC on one hot path.

## 2. BFF (Backend for Frontend) for the mobile app

```mermaid
flowchart LR
  subgraph Clients
    IOS[iOS app]
    AND[Android app]
    WEB[Web app]
  end
  GW[API gateway<br/>TLS, authN, rate limits, routing]
  BFFM[Mobile BFF]
  BFFW[Web BFF]
  ORD[order-service]
  POR[portfolio-service]
  PRI[pricing-service]
  NOT[notification-service]
  IOS --> GW
  AND --> GW
  WEB --> GW
  GW --> BFFM
  GW --> BFFW
  BFFM --> ORD
  BFFM --> POR
  BFFM --> PRI
  BFFW --> ORD
  BFFW --> POR
  BFFW --> PRI
  POR -. events .-> NOT
```

What a BFF does:
- **Aggregates** several services into screen-shaped responses ("portfolio home": positions + current prices + open
  orders) in one round trip, which matters on high-latency mobile networks.
- **Trims and adapts** payloads (no 40-field instrument object when the screen shows 4), localizes, formats for display.
- Owns client-specific concerns: app-version compatibility, feature flags, push registration, pagination sizes.
- Can hold the token-handling logic (token exchange to internal audiences); for web, the BFF pattern lets tokens stay
  server-side with an HttpOnly session cookie (then CSRF protection is required again).

Trade-offs and rules:
- Owned by the **client team**, one BFF per client type (mobile, web), so it evolves with the UI. A single "BFF for
  everyone" becomes a second monolithic API.
- **No business rules**: buying power, order validation and state transitions stay in domain services; otherwise iOS and web
  diverge.
- Extra hop and extra service to run; needs the same resilience discipline (timeouts, partial responses when a
  non-critical downstream fails, e.g. show positions without news).
- Writes usually pass through with minimal transformation (and keep the Idempotency-Key and If-Match headers intact).

## 3. API gateway responsibilities

| Belongs in the gateway | Does NOT belong in the gateway |
|---|---|
| TLS termination, HTTP/2, compression | Business rules (order validation, pricing logic) |
| Authentication: token validation, API keys, mTLS for partners | Object-level authorization needing domain data (BOLA checks) |
| Coarse authorization: scopes per route | Orchestration of multi-step business workflows |
| Rate limiting, quotas, spike arrest (429 + Retry-After) | Data transformation that encodes domain knowledge |
| Routing (by path, version, header), canary/blue-green weights | Long-running processing |
| Request size limits, schema validation (optional), WAF integration | Idempotency storage of business operations (it lacks the transaction context) |
| CORS, security headers | |
| Observability: access logs, metrics, tracing headers (traceparent), correlation ids | |
| Caching of public, cacheable GETs | |
| Deprecation headers / sunset enforcement, API inventory | |

Typical AWS options: Amazon API Gateway (REST/HTTP APIs, usage plans, Lambda authorizers, WAF), or an ALB plus an in-cluster
gateway; check the current feature matrix and limits in the AWS docs before choosing, they differ between API types.

Pitfalls:
- The gateway becomes a **distributed monolith** when teams push logic into it ("just add a transformation there").
- Double retries/timeouts: gateway timeout must be **longer** than the service's total budget, and gateway retries off for
  non-idempotent methods.
- Single point of failure and of misconfiguration: config as code, reviewed, tested, with staged rollouts.

## 4. Interview soundbites

- "REST at the edge, events between services, gRPC only where the numbers justify it."
- "The command 'place order' is synchronous because the user needs an id and an accept/reject; everything that reacts to
  the order is asynchronous."
- "A BFF per client type, owned by the client team, with no business rules; the gateway does cross-cutting edge concerns
  and nothing domain-specific."
