# 09 - REST and API design (senior level)

> Running example: the public **Orders API** of `order-service` at Acme Invest (place, read, list, amend, cancel
> orders), plus `order-service` as a *consumer* of `pricing-service` and `execution-service`.

## What you must be able to say

1. REST is an architectural style (resources, a uniform interface, stateless messages, cacheability). Most "REST APIs" are Richardson level 2, and that is fine if the HTTP semantics are correct.
2. I pick methods and status codes from their **contract** (safe, idempotent, cacheable), not by habit: 201 + Location, 202 for async work, 409 vs 412 vs 422, 428 when If-Match is missing, 429 + Retry-After, 503 for a dependency outage.
3. Money-moving POSTs are made retry-safe with **idempotency keys** (stored response, request fingerprint, concurrent-duplicate handling, expiry), and concurrent edits are guarded with **ETag + If-Match**.
4. Design for evolution: cursor pagination, additive-only changes, tolerant readers, RFC 9457 errors, explicit deprecation (Deprecation/Sunset headers), contract-first OpenAPI with breaking-change checks in CI.
5. Security is per object, not per endpoint: OAuth2 scopes gate the API, but every id in a request is checked against the caller (BOLA is OWASP API1:2023). As a client: timeouts everywhere, few retries with jittered backoff, only on idempotent operations, behind a circuit breaker.

---

## Map of this directory

| File | What it covers |
|---|---|
| `README.md` (this file) | REST, HTTP semantics, API design, summary of everything, mistakes, interview Q&A |
| [`idempotency-keys.md`](idempotency-keys.md) | Full design of `Idempotency-Key` for POST: storage, scope, expiry, replay, races, failure modes |
| [`security.md`](security.md) | OAuth2/OIDC, JWT validation, scopes vs object authorization, mTLS, rate limiting, OWASP API Top 10 (2023) mapped to mitigations, CORS, PII |
| [`consuming-apis.md`](consuming-apis.md) | Timeouts, retries, backoff + jitter, circuit breaker, client-side idempotency, RestClient vs WebClient vs HTTP interfaces, pagination |
| [`contract-first-and-governance.md`](contract-first-and-governance.md) | OpenAPI 3.1, codegen trade-offs, consumer-driven contracts (Pact, Spring Cloud Contract), governance, docs, versioning in practice |
| [`api-styles-and-gateways.md`](api-styles-and-gateways.md) | REST vs gRPC vs GraphQL vs async messaging vs webhooks, BFF for mobile, API gateway responsibilities |
| `snippets/order-service/...` | Spring Boot 3 implementation, see [Snippets](#snippets) |

---

## 1. REST, properly

### 1.1 What REST actually is

REST (Roy Fielding's dissertation, 2000) is a set of **constraints** on an architecture. If a system respects them it
gets certain properties (scalability, evolvability, visibility to intermediaries). It is not "JSON over HTTP".

| Constraint | Meaning | What it buys you | Where you see it in Acme Invest |
|---|---|---|---|
| Client-server | UI and data storage evolve separately | Independent deployability | Mobile app vs `order-service` |
| Stateless | Every request carries everything needed to process it (token, ids, preconditions) | Any instance can serve any request; horizontal scaling; simple failover | JWT per request, no HTTP session |
| Cacheable | Responses declare whether and how long they can be reused | Fewer round trips, less load | `Cache-Control`, `ETag`, 304 |
| Uniform interface | Resources identified by URIs; manipulated through representations; self-descriptive messages; hypermedia as the engine of application state (HATEOAS) | Generic intermediaries (proxies, gateways, caches) understand the traffic | Same verbs, status codes and headers on every API |
| Layered system | A client cannot tell if it talks to the origin or an intermediary | Gateways, CDNs, WAFs can be inserted transparently | API gateway in front of every service |
| Code on demand (optional) | Server can send executable code | Rarely relevant for APIs | - |

"Stateless" is about **session state on the server between requests**, not about the server having no data. The
orders table is resource state; it is fine. A server-side "current wizard step" for a client would violate it.

### 1.2 Resources vs RPC style

| | Resource-oriented (REST) | RPC over HTTP |
|---|---|---|
| URI names | Things: `/v1/orders/{id}` | Actions: `/placeOrder`, `/getOrderStatus` |
| Verb carries | The operation (`GET`, `POST`, `PATCH`...) | Nothing; usually all `POST` |
| Caching, retries by intermediaries | Work out of the box (GET is safe, PUT is idempotent) | Impossible to infer: everything is a POST |
| Good for | CRUD-ish entities, lifecycles, public APIs | Commands that are genuinely not resources, internal high-performance calls (gRPC) |

Real APIs need **both**: some operations are actions, not field updates (cancel an order, execute a transfer). Two honest
ways to model them:
- **A sub-resource for the action**: `POST /v1/orders/{id}/cancel` (what this repo does) or a noun
  `POST /v1/orders/{id}/cancellations` if you want to keep the cancellation request as a resource with its own state.
- **Custom method syntax** (Google AIP style): `POST /v1/orders/{id}:cancel`.

What you should NOT do: `DELETE /orders/{id}` for a cancel. The order does not disappear (regulators require you to keep
it), and DELETE's idempotency semantics ("the resource is gone") do not match "a cancel request was sent to the exchange
and may still lose the race against a fill". Also avoid `PATCH {"status":"CANCELLED"}`: it turns a business command with
side effects into a field update, so the server has to reverse-engineer intent from a diff.

### 1.3 Richardson Maturity Model

```mermaid
flowchart LR
  L0["Level 0<br/>One endpoint, one verb<br/>POST /api {action: placeOrder}"] --> L1["Level 1<br/>Resources<br/>POST /orders/123"]
  L1 --> L2["Level 2<br/>HTTP verbs + status codes<br/>GET/POST/PATCH, 201, 404, 412"]
  L2 --> L3["Level 3<br/>Hypermedia controls<br/>responses carry links/actions"]
```

Use it as a vocabulary, not a scorecard. Level 2 done **correctly** (right methods, right codes, conditional requests,
caching headers) gives 90 % of the value. Many APIs claim level 2 and break it: `200 OK` with `{"error": ...}`, GETs
with side effects, POST for everything.

### 1.4 HATEOAS, honestly assessed

The idea: the client knows only the entry URI and the media types; every next step is discovered through links in
responses, so the server can change URIs and workflows without breaking clients.

Why it rarely happens in practice:
- Clients are written by humans against documentation (OpenAPI), with screens designed for specific flows. They
  hard-code what to call; a generic "hypermedia client" that adapts to new links is rare outside browsers.
- Links alone do not describe semantics. A client still needs to know what `cancel` means and what body to send.
- Formats (HAL, JSON:API, Siren) add weight and tooling friction; codegen from OpenAPI ignores them.

Where it **does** pay off, cheaply:
- **Pagination links** (`next`): clients follow them instead of building URLs.
- **Available actions** reflecting state: `_links.cancel` is present only while the order is cancellable. The UI shows
  or hides the Cancel button without re-implementing the order state machine. That is the version used in
  [`OrderApiMapper`](snippets/order-service/src/main/java/com/acme/invest/order/api/OrderApiMapper.java).
- `Location` on 201/202, which is hypermedia too.

Interview answer: "I apply hypermedia where it removes logic from clients (pagination, state-dependent actions), and I do
not pretend clients are generic. I will not sell level 3 as a goal in itself."

---

## 2. HTTP semantics that matter

Reference: RFC 9110 (HTTP Semantics), RFC 9111 (HTTP Caching). Both from 2022, they replace RFC 7230-7235.

### 2.1 Methods

| Method | Safe | Idempotent | Cacheable | Request body | Typical use | Acme Invest |
|---|---|---|---|---|---|---|
| GET | yes | yes | yes | no meaning (do not use) | Read | `GET /v1/orders/{id}` |
| HEAD | yes | yes | yes | no | Headers only (existence, ETag, size) | Cheap existence check |
| OPTIONS | yes | yes | no | rarely | Capabilities; CORS preflight | Browser preflight |
| POST | no | **no** | only with explicit freshness (almost never) | yes | Create in a collection, actions, anything else | Place order, cancel |
| PUT | no | yes | no | yes | Create/replace at a client-known URI | `PUT /v1/watchlists/{id}` |
| PATCH | no | **not guaranteed** | no | yes | Partial update | Amend limit price |
| DELETE | no | yes | no | no meaning | Remove | Delete a saved watchlist |

Definitions you must get exactly right:
- **Safe**: the client does not request a state change. The server may still log or count; it must not, say, place an
  order because of a GET. Crawlers, prefetchers and caches rely on this.
- **Idempotent**: the **intended effect on the server** of N identical requests equals that of one. It does **not** mean
  the same response: `DELETE` gives 204 then 404, and that is fine. It is what makes automatic retries safe.
- POST is neither, which is why POST needs an idempotency key when retries are possible (always, on mobile networks).
- PATCH is idempotent for JSON Merge Patch with absolute values (`{"limitPrice": ...}`) but not for operations like
  "increment quantity by 1". The method does not promise it, so clients and proxies cannot assume it.

### 2.2 Status codes, and when to use each

| Code | Meaning | Use it when | Acme Invest example |
|---|---|---|---|
| 200 OK | Success with a body | Read, or a write that returns the new state | GET order; synchronous cancel |
| 201 Created | Resource created | POST/PUT created something. Add `Location` with its URI, and usually the representation | Order placed |
| 202 Accepted | Accepted, not finished | Work continues asynchronously. Return a status resource URI (`Location`) | Cancel of an order already at the exchange |
| 204 No Content | Success, nothing to return | DELETE, or a PUT where echoing is pointless | Delete a watchlist |
| 304 Not Modified | Your cached copy is still valid | Conditional GET with a matching `If-None-Match` | Polling an order |
| 400 Bad Request | Malformed or invalid input | Syntax errors, type errors, failed field validation, unknown properties | Bad ISIN format |
| 401 Unauthorized | **Not authenticated** | Missing, expired, invalid token. Must send `WWW-Authenticate` | Expired JWT |
| 403 Forbidden | Authenticated but **not allowed** | Missing scope, or no right on this object | Token lacks `orders:write`; foreign account |
| 404 Not Found | No such resource (for you) | Also to hide existence of resources the caller may not see | Order of another customer |
| 409 Conflict | Conflicts with current state | Valid request, but the state forbids it; or a concurrent request with the same idempotency key | Cancel a FILLED order |
| 412 Precondition Failed | A conditional header evaluated to false | `If-Match` does not match the current ETag | Stale ETag on cancel |
| 413 Content Too Large | Body too big | Enforce size limits | 1 MB order body |
| 415 Unsupported Media Type | Wrong `Content-Type` | Body format not accepted | PATCH sent as `application/json` |
| 422 Unprocessable Content | Well-formed, semantically refused | Business-rule rejection; idempotency key reused with another payload | Insufficient buying power |
| 428 Precondition Required | You must send a precondition | Write without `If-Match` where one is mandatory (RFC 6585) | Cancel without If-Match |
| 429 Too Many Requests | Rate limited | Add `Retry-After` (RFC 6585) | Gateway quota |
| 500 Internal Server Error | Our bug | Unexpected exception. Never put internals in the body | NPE |
| 502 / 504 | Bad gateway / gateway timeout | Set by proxies/gateways when the upstream failed / was too slow | Gateway in front of order-service |
| 503 Service Unavailable | Temporarily unable | Overload, maintenance, or a hard dependency down. Add `Retry-After` | pricing-service down |

The three pairs interviewers love:
- **401 vs 403**: identity vs permission. 401 means "authenticate (again)", 403 means "re-authenticating will not help".
- **400 vs 422**: 400 = the request is broken (client must fix it); 422 = the request is fine but the business says no.
  Teams draw the line differently; what matters is being consistent and documenting it. Here: field/format validation is
  400, business rules are 422 with a machine-readable `code`.
- **409 vs 412**: 412 is only for failed **HTTP preconditions** (If-Match / If-Unmodified-Since). 409 is "your request
  conflicts with the resource's current state" regardless of headers. Without If-Match you could only answer 409 for a
  lost update, and the client would not know whether the conflict is about versions or business state.

Avoid: 200 with an error body (breaks monitoring, retries, caches), 500 for client mistakes (pages your on-call, inflates
error budgets), 404 for "endpoint exists but you sent bad data".

### 2.3 Headers worth knowing

| Header | Direction | Purpose |
|---|---|---|
| `Content-Type` / `Accept` | both | Media type of the body / what the client accepts (content negotiation) |
| `Location` | response | URI of the created resource (201) or of the status resource (202) |
| `ETag` | response | Validator of the current representation (version) |
| `If-None-Match` / `If-Modified-Since` | request | Conditional GET: send 304 if unchanged |
| `If-Match` / `If-Unmodified-Since` | request | Conditional write: only apply if unchanged (optimistic concurrency) |
| `Cache-Control` | both | Caching policy |
| `Vary` | response | Which request headers change the response (e.g. `Accept`, `Accept-Language`), so caches key on them |
| `Retry-After` | response | Seconds or date to wait (429, 503, 202 polling) |
| `Idempotency-Key` | request | Client key making a POST retry-safe (IETF Internet-Draft, see below) |
| `Authorization` / `WWW-Authenticate` | request / response | Credentials / challenge on 401 |
| `Deprecation` / `Sunset` / `Link rel="deprecation"` | response | Lifecycle signals (RFC 9745 / RFC 8594) |
| `traceparent` | request | W3C Trace Context for distributed tracing |
| `X-Correlation-Id` (or `X-Request-Id`) | both | Common convention for log correlation (not a standard) |

### 2.4 Content negotiation

- The client sends `Accept: application/json`; the server picks a representation and sets `Content-Type`. If it cannot,
  `406 Not Acceptable`. If the request body type is unsupported, `415`.
- Errors use `application/problem+json` (RFC 9457). Spring's Jackson converter supports that media type for
  `ProblemDetail`; the exact `Content-Type` still goes through content negotiation against the client's `Accept`, so
  document that clients must handle problem bodies on every 4xx/5xx and test it (the MockMvc test asserts it).
- Media-type versioning (`application/vnd.acme.order.v2+json`) is the "purest" versioning strategy and the least
  convenient: harder to test in a browser, to route at a gateway, and to cache (needs `Vary: Accept`).
- Merge patch requires its own media type: `Content-Type: application/merge-patch+json`. That is how the server knows
  `null` means "remove".

### 2.5 Caching

```mermaid
sequenceDiagram
  participant App as Mobile app
  participant API as order-service
  App->>API: GET /v1/orders/0b9d...
  API-->>App: 200 OK, ETag: "2", Cache-Control: no-cache, private
  Note over App: stores body + ETag
  App->>API: GET /v1/orders/0b9d...  If-None-Match: "2"
  API-->>App: 304 Not Modified (no body)
  Note over API: a partial fill arrives, version -> 3
  App->>API: GET /v1/orders/0b9d...  If-None-Match: "2"
  API-->>App: 200 OK, ETag: "3", new body
```

Key `Cache-Control` directives:
- `max-age=N`: fresh for N seconds, reuse without asking. Good for reference data (instrument master data, FX
  currency lists), never for an order's status.
- `no-cache`: may store, **must revalidate** before each use (cheap with ETags). Despite the name it does cache.
- `no-store`: do not store at all. For highly sensitive responses (statements with PII, tokens).
- `private`: only the end client may cache; shared caches (CDN, corporate proxy) must not. Any per-user data.
- `public`, `s-maxage`: allow and tune shared caches. Market data snapshots for anonymous users could use a short
  `s-maxage` at the CDN.
- `stale-while-revalidate`: serve stale while refreshing in the background (RFC 5861). Nice for non-critical reads.

ETags:
- **Strong** `"3"`: byte-for-byte (or semantically, for our purposes) identical; required for `If-Match`.
- **Weak** `W/"3"`: semantically equivalent; enough for `If-None-Match` on GET.
- Generate them from a **version column** (cheap, exact) rather than hashing the serialized body. Spring's
  `ShallowEtagHeaderFilter` hashes the body: saves bandwidth, but the server still does all the work, and it cannot
  support `If-Match` on writes.

### 2.6 Optimistic concurrency with If-Match

The real problem in a broker: a customer looks at an open LIMIT order, decides to cancel or amend it. Meanwhile, a
partial fill arrives from the exchange. Without a precondition the action is applied to a state the customer never saw.

```mermaid
sequenceDiagram
  participant C as Customer app
  participant O as order-service
  participant DB as orders table
  participant X as execution-service
  C->>O: GET /v1/orders/42
  O-->>C: 200, ETag: "3" (ROUTED)
  X->>O: fill event (PARTIALLY_FILLED)
  O->>DB: UPDATE ... version = 4
  C->>O: POST /v1/orders/42/cancel, If-Match: "3"
  O->>DB: UPDATE orders SET status='CANCELLED', version=version+1 WHERE order_id=42 AND version=3
  DB-->>O: 0 rows
  O-->>C: 412 Precondition Failed (problem+json)
  C->>O: GET /v1/orders/42
  O-->>C: 200, ETag: "4" (PARTIALLY_FILLED, 6 of 10 filled)
  Note over C: user sees the fill, decides again
```

Rules applied in the snippets:
- ETag = version column; conditional `UPDATE ... WHERE version = ?` is the lock
  ([`JdbcOrderRepository.markCancelled`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/JdbcOrderRepository.java)).
- `If-Match` is **mandatory** on writes to orders: missing -> `428`. Otherwise lazy clients skip it and you are back to
  last-write-wins.
- Order of checks: authenticate -> load + object authorization (404 if not yours) -> precondition (428/412) -> business
  state (409) -> apply.
- Make end states idempotent: cancelling an order that is already CANCELLED returns 200 with the current state, even with
  an old ETag, so a client retrying after a lost response does not get a confusing 412.

---

## 3. API design

### 3.1 Naming and structure

- Plural nouns for collections, ids for items: `/v1/orders`, `/v1/orders/{orderId}`.
- Lowercase, hyphenated path segments (`/price-alerts`), camelCase JSON properties (match the main client languages;
  whatever you choose, be consistent across ALL APIs of the company: that is a governance rule, not a team choice).
- Nest only for real ownership and **one level**: `/v1/accounts/{accountId}/orders` (the list is scoped by account and
  easy to authorize). Give each item **one canonical URI**: `/v1/orders/{orderId}`, not also
  `/v1/accounts/{a}/orders/{o}`. Deep nesting (`/accounts/1/portfolios/2/positions/3/lots/4`) couples clients to your
  hierarchy and multiplies authorization paths.
- Opaque, non-guessable ids (UUIDs). Sequential ids leak business volume and invite enumeration (BOLA probing).
- No verbs in paths except explicit action sub-resources (`/cancel`), no file extensions, no trailing slashes.

### 3.2 Filtering, sorting, field selection

- Filters as query params with explicit names: `?status=NEW&status=ROUTED&createdFrom=2026-12-01T00:00:00Z`.
  Repeat the parameter for "IN" semantics; document it (`style: form, explode: true` in OpenAPI).
- Sorting: `?sort=-createdAt,isin` (minus = descending) if you need it. Every sortable field needs an index and, with
  cursor pagination, a unique tie-breaker. Offer few sort orders; each one is a performance commitment.
- Allow-list filter and sort fields. Never pass them into SQL by string concatenation.
- Avoid inventing a query language in the URL. If clients truly need arbitrary queries, that is a signal for a search
  endpoint (`POST /v1/orders/search` with a body, safe in practice but not by HTTP semantics, document it), a reporting
  store, or GraphQL.
- Sparse fieldsets (`?fields=orderId,status`) save bandwidth for mobile but complicate caching and codegen. A BFF often
  solves the same problem better.

### 3.3 Pagination: offset vs cursor (keyset)

| | Offset / limit (`?page=3&size=50`) | Cursor / keyset (`?cursor=...&limit=50`) |
|---|---|---|
| SQL | `ORDER BY created_at DESC LIMIT 50 OFFSET 100` | `WHERE (created_at, order_id) < (:c, :i) ORDER BY created_at DESC, order_id DESC LIMIT 51` |
| Cost of deep pages | Grows with the offset: the DB reads and discards all previous rows | Constant: index range scan from the position |
| Consistency under inserts/deletes | Rows shift: duplicates or gaps between pages (new orders arrive constantly) | Stable: position is a value, not a count |
| Jump to page N / total count | Easy | Not possible (by design); total count is a separate, expensive question |
| Client complexity | Trivial | Must pass back an opaque token |
| Works with | Any sort | Sorts with a unique, indexed key (add a tie-breaker) |
| Fits | Small, mostly static admin lists | Feeds, histories, anything large or append-heavy: orders, trades, statements |

Implementation notes (see [`OrderController.list`](snippets/order-service/src/main/java/com/acme/invest/order/api/OrderController.java),
[`CursorCodec`](snippets/order-service/src/main/java/com/acme/invest/order/api/http/CursorCodec.java),
[`JdbcOrderRepository.findPage`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/JdbcOrderRepository.java)):
- Sort key `(created_at DESC, order_id DESC)`. `order_id` is the tie-breaker; without it, two orders with the same
  timestamp straddling a page boundary get skipped or duplicated.
- Composite index `(account_id, created_at DESC, order_id DESC)` matches the query exactly.
- Fetch `limit + 1` rows to compute `hasMore` without `COUNT(*)`.
- Cursor = base64url of (createdAt, orderId, filter fingerprint) + truncated HMAC. Opaque, so the sort can change later;
  signed, so it cannot be forged; bound to the filters, so reusing it with other filters fails cleanly (400). It is not
  encrypted: it reveals a timestamp and an id that the caller already has. Encrypt if the key contains anything else.
- Return `{"items": [...], "page": {"hasMore", "nextCursor", "next"}}`. Never a bare array (cannot add metadata later).
- Cap `limit` (here 200). Unbounded page sizes are an OWASP API4 (resource consumption) issue.

### 3.4 Partial updates: PUT vs PATCH, Merge Patch vs JSON Patch

| | PUT | PATCH + JSON Merge Patch (RFC 7396) | PATCH + JSON Patch (RFC 6902) |
|---|---|---|---|
| Body | Full representation | Partial document: `{"limitPrice": {...}}` | List of operations: `[{"op":"replace","path":"/limitPrice/amount","value":"184.90"}]` |
| Media type | `application/json` | `application/merge-patch+json` | `application/json-patch+json` |
| Remove a field | Omit it (replace semantics) | Set it to `null` | `{"op":"remove"}` |
| Arrays | Replaced | Replaced entirely (cannot edit one element) | Index-level ops, plus `test` for preconditions |
| Idempotent | Yes | Yes with absolute values | Not in general (`add` to an array appends again) |
| Risk | Lost updates of fields the client did not know about (new fields added later get wiped) | Cannot set a value to JSON `null` explicitly | Complex to validate; paths couple clients to the JSON layout |
| Use when | Client owns the whole resource (settings documents) | Most business partial updates | Large documents with array edits; rare in business APIs |

PUT's hidden trap: an old client that does not know a newly added field sends the representation without it and
**erases** it. That is why PUT on evolving resources needs If-Match and tolerant handling, and why PATCH is the common
choice. Also: a PATCH is still a write: require If-Match (the amend endpoint does).

In Java, binding merge patch to a record loses the difference between "absent" and "null". The snippet parses a
`JsonNode` and rejects immutable or unknown fields explicitly
([`OrderMergePatch`](snippets/order-service/src/main/java/com/acme/invest/order/api/dto/OrderMergePatch.java)).
Never "apply the JSON to the entity" generically: that is mass assignment (OWASP API3).

### 3.5 Bulk operations

Options for "cancel all my open orders" or "upload 500 standing orders":
1. **Loop on the client**: simplest, N round trips, each with its own idempotency key. Fine for small N.
2. **Batch endpoint, per-item results**: `POST /v1/orders/batch` with up to N items; respond **207 Multi-Status**-style
   or simply `200` with a per-item result array (`{index, status, order | problem}`). Partial success is normal; do not
   pretend it is atomic. One idempotency key for the batch, plus a client reference per item.
3. **Async job**: `POST /v1/order-imports` -> `202` + `Location: /v1/order-imports/{id}`; poll the job resource or get a
   webhook. Use for large or slow batches.
4. **Domain command**: `POST /v1/accounts/{id}/orders/cancel-all` when the business meaning is one action.
Always cap batch size, and rate-limit by items, not by requests.

### 3.6 Long-running and asynchronous operations

```mermaid
sequenceDiagram
  participant C as Client
  participant API as order-service
  participant Q as Kafka / workers
  C->>API: POST /v1/orders/42/cancel (If-Match)
  API->>Q: CancelRequested (outbox -> orders.v1)
  API-->>C: 202 Accepted, Location: /v1/orders/42, Retry-After: 1
  loop until terminal or push received
    C->>API: GET /v1/orders/42 (If-None-Match)
    API-->>C: 304 or 200 with new status
  end
  Q-->>API: CANCELLED confirmed by venue
  API-->>C: webhook order.cancelled / push notification / SSE event
```

- **202 + status resource**: the order itself is the status resource here. For operations without a natural resource
  (statement generation, bulk import) create a job resource: `{"status": "RUNNING", "progress": 0.4, "result": null}`,
  and on completion either embed the result or link to it (`303 See Other` from the job is the classic pattern).
- **Polling**: simple and firewall-proof. Make it cheap: ETag + 304, `Retry-After`, backoff on the client.
- **Webhooks**: server-to-server push (partners, B2B). Requirements: HMAC-signed payloads with timestamp (replay
  protection), at-least-once delivery with retries and backoff, receivers must deduplicate by event id, a re-delivery /
  event-list endpoint for reconciliation, and never assume ordering.
- **Server-Sent Events (SSE)**: one-way server-to-client stream over HTTP (`text/event-stream`), auto-reconnect with
  `Last-Event-ID`. Good for a web trading screen with live order status. WebSockets only when you need bidirectional
  traffic. For mobile apps in the background, OS push notifications.

### 3.7 Idempotency keys for POST (summary)

Full design in [`idempotency-keys.md`](idempotency-keys.md). The short version:
- The client generates a unique key per **logical operation** (one tap on "Buy"), and reuses it for every retry.
- The server stores `(principal, key) -> request fingerprint + status + response`. First request: execute and store.
  Retry with same fingerprint: **replay** the stored response, do not execute. Same key, different request: **422**.
  Same key while the first is still running: **409** (client retries later). These codes follow the IETF draft
  `draft-ietf-httpapi-idempotency-key-header`, which is still an Internet-Draft (revision -09 when this was written),
  not an RFC.
- Keys expire (24 h here). A unique constraint on `orders(account_id, idempotency_key)` is the backstop.

### 3.8 Error model: RFC 9457 Problem Details

RFC 9457 (2023) **obsoletes RFC 7807** with the same core model. Spring Framework 6+ supports it natively:
`ProblemDetail`, `ErrorResponse`, `ErrorResponseException`, and `ResponseEntityExceptionHandler`; Spring Boot can enable it
for built-in exceptions with `spring.mvc.problemdetails.enabled=true` (unnecessary if you extend
`ResponseEntityExceptionHandler` yourself, as the snippet does).

```json
{
  "type": "https://api.acme-invest.example/problems/business-rule-violation",
  "title": "Order rejected",
  "status": 422,
  "detail": "Buying power 1200.00 USD is lower than the estimated order value 1852.00 USD",
  "instance": "/v1/accounts/ACC-1/orders",
  "code": "INSUFFICIENT_BUYING_POWER",
  "traceId": "6e0c63257de34c92bf9efcd03927272e"
}
```

- `type` is the stable, documented identifier clients switch on. Make it a URI that resolves to human docs.
- `title` is a short summary of the type; `detail` is about this occurrence; neither is for program logic.
- Extension members (`errors`, `code`, `traceId`) are allowed and should be in the OpenAPI spec.
- Validation errors: one entry per field with a JSON Pointer (`"pointer": "#/quantity"`).
- Never leak stack traces, SQL, class names, or internal hostnames. Log them with the traceId instead.
- Note for Spring Framework 7.1+: `instance` is no longer filled with the request path by default; set it yourself if you
  want it (the snippet does).

Implementation: [`ApiExceptionHandler`](snippets/order-service/src/main/java/com/acme/invest/order/api/error/ApiExceptionHandler.java).

### 3.9 Versioning and backward compatibility

**Rule zero: avoid breaking changes**, so that versions are rare events. Compatibility rules for a published API:

| Change | Compatible? | Notes |
|---|---|---|
| Add an optional request field | yes | Server must default it |
| Add a response field | yes **if** clients are tolerant readers | Make tolerance part of the contract; generated clients must not fail on unknown properties |
| Add a new endpoint | yes | |
| Add a new enum value in a response | **often breaks** | Generated clients with closed enums throw. Document enums as extensible from day one (`x-extensible-enum`) |
| Make an optional request field required | no | |
| Remove or rename a field, change its type or format | no | Including number -> string, or changing date format |
| Tighten validation (shorter max length) | no | Previously valid requests start failing |
| Change status codes or error `type`s | no | Clients branch on them |
| Change default page size, sort order, or semantics of a field | no, even if the schema is identical | Behavioural breaking change |

Strategies when you must break:

| Strategy | Example | Pros | Cons |
|---|---|---|---|
| URI major version | `/v1/orders`, `/v2/orders` | Explicit, easy routing at the gateway, easy to test and log | "Version the whole API" granularity; URIs of the same resource differ |
| Header | `API-Version: 2026-12-01` (date-based, Stripe style) | URIs stay stable; fine-grained; per-client pinning | Invisible in logs/browsers unless you add it; needs gateway/middleware support |
| Media type | `Accept: application/vnd.acme.order.v2+json` | Per-representation versioning, REST-purist | Hardest for tooling, caching needs `Vary: Accept` |
| Query param | `?version=2` | Easy | Pollutes caching keys and links; generally discouraged |

My default for a broker's public/mobile APIs: **URI major version** + additive evolution within it + expand/contract
migrations, because routing, observability and multi-version deployments at the gateway are simple. Run v1 and v2 side by
side; v1 is often a thin adapter over v2's service layer. Spring Framework 7 (Boot 4) adds first-class API versioning
(server-side mapping by version and a client-side `ApiVersionInserter`); on Boot 3 you do it with path prefixes.

Mobile matters: you cannot force users to upgrade. Old app versions stay in the field for months, so the old API must
live until analytics show negligible traffic, or until a forced-upgrade screen is acceptable.

### 3.10 Deprecation and sunset

- Announce in docs + changelog + direct contact for B2B consumers.
- Signal it **in every response** of the deprecated endpoint:
  - `Deprecation: @1767225600` (RFC 9745, 2025; value is a structured-field date: `@` + Unix seconds).
  - `Sunset: Wed, 30 Jun 2027 23:59:59 GMT` (RFC 8594; HTTP-date; must not be earlier than the deprecation date).
  - `Link: <https://developer.acme-invest.example/migrations/orders-v1>; rel="deprecation"; type="text/html"`.
- Measure: log and dashboard calls per client id and app version to the deprecated endpoint. Sunset when traffic is
  near zero, not when the calendar says so; contact the remaining callers.
- Brownouts (planned short outages of the old version) flush out forgotten integrations before the final shutdown.

### 3.11 Dates, times and money in JSON

- Instants: ISO 8601 / RFC 3339 strings, **UTC with `Z`**: `"2026-12-08T09:30:00.123Z"`. Map to `Instant`. Store as
  `TIMESTAMPTZ`. Never epoch numbers without units, never local time without an offset.
- Local dates where a date is a business concept (trade date, settlement date T+1/T+2, birth date): `"2026-12-10"` ->
  `LocalDate`. A trade date is the exchange's calendar date, not a UTC instant truncated to a day.
- Time zones: if needed, send IANA ids (`"Europe/Madrid"`), not offsets, for anything recurring (market opening hours
  change with DST).
- Money: `{"amount": "185.20", "currency": "USD"}`. The amount is a **string**: JSON numbers are binary doubles in
  JavaScript and in many default parsers, so `0.1 + 0.2` problems and silent rounding of large values happen in clients
  you do not control. In Java: `BigDecimal` + `java.util.Currency` (ISO 4217). Serialize with `toPlainString()` (never
  `1E+3`).
- Precision is a domain decision: EUR has 2 minor-unit digits, JPY 0, some cryptos 8+. Prices can need more precision than
  the currency's minor unit (sub-penny quotes, FX rates). Model `Price` and `Money` separately if needed, and specify the
  rounding mode (e.g. `HALF_EVEN` for interest, explicit truncation rules for fees) in the contract.
- Quantities of fractional shares: decimal strings too, with a documented max scale.

---

## 4. Security (summary)

Details and code in [`security.md`](security.md).
- **AuthN**: OAuth 2.x + OIDC. Mobile/web customers: Authorization Code + PKCE. Service-to-service: Client Credentials
  (or mTLS / workload identity). Never the password grant or the implicit flow.
- **Tokens**: validate signature (JWKS, pinned algorithms), `iss`, `aud`, `exp`/`nbf`; short lifetimes; sender-constrained
  tokens (mTLS-bound or DPoP) for high-value APIs.
- **AuthZ in two layers**: scopes (`orders:write`) at the edge/filter chain, and **object-level checks in code** on every
  id (BOLA). Return 404 for other customers' orders.
- **Input**: schema validation, `additionalProperties: false`, size limits, allow-listed sort/filter fields.
- **Abuse**: rate limits per client and per user at the gateway, 429 + Retry-After; business-flow protection (e.g. max
  orders per minute per account).
- **Transport**: TLS everywhere, mTLS inside the mesh or for partners.
- **PII**: minimal fields, masking in logs, no PII in URLs (they end up in access logs and browser history).
- **CORS**: only for browser clients, explicit allow-list of origins, never `*` with credentials.

## 5. Contract-first and governance (summary)

Details in [`contract-first-and-governance.md`](contract-first-and-governance.md). The OpenAPI 3.1 document is reviewed
before code, linted (Spectral rulesets encoding the company style guide), diffed against the released version to block
breaking changes in CI, used to generate server interfaces and client SDKs (or validated against the code), and published
to the developer portal. Consumer-driven contract tests (Pact or Spring Cloud Contract) prove that providers still satisfy
what consumers actually use. OpenAPI 3.2 was published in September 2025; check tooling support before adopting it.

## 6. Consuming APIs well (summary)

Details in [`consuming-apis.md`](consuming-apis.md). Connect + read timeouts on every client (no infinite defaults), a
total deadline per user request, at most 2 retries with exponential backoff and jitter only for idempotent calls or calls
with an idempotency key, a circuit breaker per dependency, bulkheads for critical paths, and fail fast with a clear 503 when
a dependency is down. In Spring: `RestClient` (Spring Framework 6.1+) for synchronous code (with virtual threads),
`WebClient` for reactive/streaming, HTTP interfaces (`@HttpExchange`, 6.0+) for declarative clients. `RestTemplate` is
deprecated as of Spring Framework 7.0.

## 7. API styles, BFF, gateways (summary)

Details in [`api-styles-and-gateways.md`](api-styles-and-gateways.md). REST for public/mobile resource APIs, gRPC for
low-latency internal calls with strong contracts, GraphQL for client-driven aggregation over many resources, async
messaging (Kafka) for events and decoupled workflows, webhooks for pushing events to partners. A BFF per client type shapes
data for the mobile app; the API gateway handles cross-cutting edge concerns (TLS, authN, rate limits, routing), never
business logic.

---

## Snippets

All under `snippets/order-service/` (Spring Boot 3.5, Java 21, base package `com.acme.invest.order`). The domain service
implementation is intentionally out of scope; the REST layer depends on the `OrderService` port.

| File | What to look at |
|---|---|
| [`src/main/resources/openapi/orders-api.yaml`](snippets/order-service/src/main/resources/openapi/orders-api.yaml) | Full OpenAPI 3.1 contract: create with Idempotency-Key, get with ETag, list with cursor, merge-patch amend, cancel 200/202, Problem schemas, OAuth2 scopes, `if/then/else` cross-field rule (validated with `openapi-spec-validator`) |
| [`api/OrderController.java`](snippets/order-service/src/main/java/com/acme/invest/order/api/OrderController.java) | Status codes, `Location`, `ETag`, conditional GET, If-Match -> 428/412, 200 vs 202 with a sealed-interface `switch`, cursor pagination, BOLA checks |
| [`api/dto/*.java`](snippets/order-service/src/main/java/com/acme/invest/order/api/dto) | Records with Bean Validation, money as strings, merge-patch parsing |
| [`api/OrderApiMapper.java`](snippets/order-service/src/main/java/com/acme/invest/order/api/OrderApiMapper.java) | DTO <-> domain mapping, state-dependent links |
| [`api/error/ApiExceptionHandler.java`](snippets/order-service/src/main/java/com/acme/invest/order/api/error/ApiExceptionHandler.java) | `@RestControllerAdvice` producing RFC 9457 `ProblemDetail` for domain, validation and built-in errors |
| [`api/http/ETags.java`](snippets/order-service/src/main/java/com/acme/invest/order/api/http/ETags.java), [`CursorCodec.java`](snippets/order-service/src/main/java/com/acme/invest/order/api/http/CursorCodec.java) | Strong ETags from versions; signed opaque cursors (pure JDK, compiled and run) |
| [`idempotency/IdempotencyFilter.java`](snippets/order-service/src/main/java/com/acme/invest/order/idempotency/IdempotencyFilter.java), [`IdempotencyStore.java`](snippets/order-service/src/main/java/com/acme/invest/order/idempotency/IdempotencyStore.java) | Idempotency-Key: fingerprint, claim, replay, 409/422, lease takeover |
| [`db/migration/V1__orders.sql`](snippets/order-service/src/main/resources/db/migration/V1__orders.sql), [`V2__idempotency_keys.sql`](snippets/order-service/src/main/resources/db/migration/V2__idempotency_keys.sql) | Orders with version + keyset index + idempotency backstop; idempotency table + purge |
| [`persistence/JdbcOrderRepository.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/JdbcOrderRepository.java) | Keyset query with row-value comparison; compare-and-set update |
| [`config/SecurityConfig.java`](snippets/order-service/src/main/java/com/acme/invest/order/config/SecurityConfig.java), [`api/AccountAccessPolicy.java`](snippets/order-service/src/main/java/com/acme/invest/order/api/AccountAccessPolicy.java) | JWT resource server, scope rules, deny-by-default; object-level authorization |
| [`client/HttpClientsConfig.java`](snippets/order-service/src/main/java/com/acme/invest/order/client/HttpClientsConfig.java), [`PricingClient.java`](snippets/order-service/src/main/java/com/acme/invest/order/client/PricingClient.java), [`QuoteApi.java`](snippets/order-service/src/main/java/com/acme/invest/order/client/QuoteApi.java), [`ExecutionClient.java`](snippets/order-service/src/main/java/com/acme/invest/order/client/ExecutionClient.java) | RestClient with timeouts, HTTP interface proxy, Resilience4j retry (jitter) + circuit breaker, idempotent POST retries with a deterministic key, lazy cursor pagination with `Stream.iterate` |
| [`test/.../OrderControllerTest.java`](snippets/order-service/src/test/java/com/acme/invest/order/api/OrderControllerTest.java) | `@WebMvcTest` + MockMvc + `jwt()`: 201/400/401/403/404/304/412/428/202 |
| [`test/.../IdempotencyIntegrationTest.java`](snippets/order-service/src/test/java/com/acme/invest/order/idempotency/IdempotencyIntegrationTest.java) | Testcontainers PostgreSQL + WebTestClient: replay, 422 mismatch, 409 concurrent duplicate |
| [`http/orders-api.http`](snippets/order-service/http/orders-api.http) | 16 example HTTP exchanges with expected responses, including deprecation headers |
| [`build.gradle.kts`](snippets/order-service/build.gradle.kts), [`application.yml`](snippets/order-service/src/main/resources/application.yml) | Dependencies and configuration |

---

## Common mistakes / red flags

- `200 OK` with `{"success": false}`. Monitoring, retries, caches and SDKs all rely on status codes.
- GET endpoints with side effects (`GET /orders/42/cancel`). Prefetchers and crawlers will cancel orders.
- Retrying POSTs without an idempotency key; or generating a **new** key on every retry (useless).
- Idempotency implemented as "check then insert" without a unique constraint: two concurrent duplicates both pass the check.
- Treating 409, 412 and 422 as synonyms; returning 500 for validation errors; 403 vs 401 confusion.
- Write endpoints without If-Match on resources that change asynchronously (orders, payments): silent lost updates.
- Weak ETags used with If-Match, or ETags computed by hashing the body (no write preconditions possible).
- Offset pagination on large, append-heavy tables; no max page size; bare JSON arrays as list responses.
- PUT used for partial updates (wipes fields); generic "apply JSON to entity" PATCH (mass assignment).
- Money as JSON numbers / `double`; timestamps without offset; trade dates computed from UTC instants.
- Closed enums in public contracts, then "just adding a value" and breaking every generated client.
- Versioning by habit (`/v2` for an additive change) or never deprecating anything.
- Scope checks only, no object-level authorization (BOLA, the number one API vulnerability).
- Returning 403 for other customers' resources (confirms they exist) and sequential ids (enumeration).
- Leaking stack traces / SQL in error bodies; PII in URLs or logs.
- `Access-Control-Allow-Origin: *` together with credentials; CORS treated as a security control for APIs (it only
  protects browsers' users, not your server).
- Clients without timeouts; retries at every layer (app, SDK, sidecar, gateway) multiplying into a retry storm;
  retrying 4xx; no jitter.
- Circuit breaker counting 4xx as failures, or wired into the service's own readiness probe (cascading restarts).
- Business logic in the API gateway.

---

## Interview questions

1. **What makes an API RESTful, and is yours level 3?**
   REST is a set of constraints: client-server, stateless, cacheable, uniform interface (resources, representations,
   self-descriptive messages, hypermedia), layered system. Ours is solid level 2: resources, correct methods, status codes,
   conditional requests and caching headers. We use hypermedia where it removes client logic (pagination `next` links,
   `cancel` link only when cancellable), not as a goal in itself, because real clients are built from docs, not generically.

2. **Safe vs idempotent? Is PATCH idempotent?**
   Safe = no requested state change (GET, HEAD, OPTIONS). Idempotent = repeating the request has the same intended effect as
   once (adds PUT, DELETE). Same effect, not same response: DELETE can return 204 then 404. PATCH is not guaranteed
   idempotent; a merge patch with absolute values is, an "increment" or JSON Patch array `add` is not. POST is neither,
   hence idempotency keys.

3. **How do you make "place order" safe to retry?**
   Idempotency-Key header, generated once per user action and reused on retries. Server stores (principal, key) with a
   fingerprint of the request and the response. First call executes and stores; retry with same fingerprint replays the
   stored response; different payload -> 422; same key in progress -> 409. Insert-if-absent on a primary key resolves races;
   a lease handles crashed attempts; a unique constraint on the orders table is the backstop; keys expire after 24 h.

4. **Two requests with the same key arrive at the same millisecond on two instances. What happens?**
   Both try `INSERT ... ON CONFLICT DO NOTHING` on the primary key. The database guarantees one wins; the loser reads the row,
   sees IN_PROGRESS with the same fingerprint and returns 409 with Retry-After. Its retry later gets the replayed response.
   Correctness comes from the unique constraint, not from application-level checks.

5. **409 vs 412 vs 422?**
   412: an HTTP precondition (If-Match) failed, the resource changed since the client read it. 409: the request conflicts with
   the current state (cancel a FILLED order) or with a concurrent request. 422: the request is valid but a business rule
   refuses it (insufficient buying power). Each tells the client a different next step: re-read, give up or reconcile, fix
   the business situation.

6. **How do you prevent lost updates on an order that changes asynchronously?**
   ETag derived from the version column, If-Match required on writes (428 if missing), conditional `UPDATE ... WHERE version = ?`.
   Zero rows updated -> re-read to distinguish 412 (version moved) from 409 (state no longer allows it). The client re-reads
   and the user decides again with the new state, e.g. after a partial fill.

7. **Offset vs cursor pagination?**
   Offset is simple and allows jumping to a page but degrades with depth (DB reads and discards rows) and produces duplicates
   or gaps when rows are inserted, which happens constantly for orders. Keyset/cursor uses `WHERE (created_at, id) < (:c, :i)`
   with a matching index: constant cost and stable pages, no total count or random access. I encode the position in an
   opaque, signed cursor so I can change it later and reject tampering.

8. **PUT vs PATCH, and which PATCH format?**
   PUT replaces the full representation and is idempotent; risky when old clients omit new fields and erase them. PATCH for
   partial updates. JSON Merge Patch is simple and fits most business updates (null = remove, arrays replaced). JSON Patch is
   an operation list with array edits and `test` ops, more powerful, more complex, not idempotent in general. Both need
   If-Match and an explicit allow-list of patchable fields.

9. **How do you model a long-running operation?**
   Return 202 with Location of a status resource (the order itself, or a job resource), plus Retry-After. Clients poll with
   conditional GETs, or receive webhooks (signed, at-least-once, deduplicated by event id) or SSE/push. Cancel of a routed
   order is the example: the exchange decides the final outcome asynchronously.

10. **What goes in an error response?**
    RFC 9457 Problem Details with a stable `type` URI, `title`, `status`, `detail`, `instance`, plus documented extensions such
    as field errors with JSON Pointers, a business `code`, and a `traceId`. No internals. Spring supports it natively with
    `ProblemDetail` and `ResponseEntityExceptionHandler`.

11. **What is a breaking change? How do you version?**
    Anything that can make an existing correct client fail: removing/renaming fields, type or format changes, new required
    inputs, stricter validation, new enum values for clients with closed enums, changed semantics or status codes. I avoid
    them with additive evolution and tolerant readers, detect them with an OpenAPI diff in CI, and when unavoidable ship a new
    URI major version side by side, deprecate the old one with Deprecation/Sunset headers and retire it based on traffic.

12. **How do you represent money and time in JSON?**
    Money as `{"amount": "185.20", "currency": "USD"}` with a decimal string and ISO 4217 code, BigDecimal internally, documented
    scale and rounding. Instants as RFC 3339 UTC strings; business dates (trade date, settlement date) as `LocalDate` strings in
    the exchange's calendar.

13. **Scopes are checked. Is the API secure?**
    No. Scopes say what the client application may do; they do not say whether this user may touch account 42. Broken object
    level authorization is API1 in the OWASP API Security Top 10 (2023). Every object id in a request must be checked against
    the caller's entitlements, close to the data; return 404 for resources of other customers.

14. **How do you validate a JWT access token?**
    Signature with keys from the issuer's JWKS (cache, handle rotation, allow only expected algorithms, never `none`), issuer,
    audience equals this API, expiry and not-before with small clock skew, then map scopes. Keep tokens short-lived; for
    high-value APIs use sender-constrained tokens (mTLS or DPoP) so a stolen token alone is useless.

15. **How do you call a flaky downstream API?**
    Connect and read timeouts sized from the dependency's latency SLO, an overall deadline, at most 2 retries with exponential
    backoff and jitter only on transient errors (I/O, 502/503/504, 429 honoring Retry-After) and only for idempotent calls or
    with an idempotency key; a circuit breaker per dependency that ignores 4xx; a bulkhead if it shares resources with critical
    paths; a clear fallback or a 503 to my caller.

16. **RestClient, WebClient, or HTTP interfaces?**
    RestClient (6.1+) for synchronous code, which with virtual threads covers most services. WebClient if the service is
    reactive end to end or needs streaming. HTTP interfaces are a declarative layer on top of either; nice for readability,
    but resilience is still added around them. RestTemplate is deprecated from Spring Framework 7.0.

17. **REST vs gRPC vs GraphQL vs Kafka for Acme Invest?**
    Public and mobile APIs: REST (cacheable, debuggable, universal). Internal low-latency, high-volume calls with strict schemas,
    e.g. pricing lookups: gRPC is a reasonable option. Aggregating many resources for a rich client: GraphQL or a BFF. Order
    lifecycle events consumed by portfolio and notifications: Kafka (`orders.v1`). Notifying B2B partners: webhooks.

18. **What does an API gateway do, and what must it not do?**
    TLS termination, authentication and token validation, coarse authorization (scopes), rate limiting and quotas, routing and
    versioned routes, request size limits, CORS, observability, maybe caching and response compression. It must not contain
    business rules or object-level authorization that needs domain data; those stay in the service.

19. **Why does the cursor include a filter fingerprint and an HMAC?**
    The position only makes sense within the same filtered, sorted result. Binding the cursor to the filters and signing it lets
    the server reject misuse or tampering with a clean 400 instead of returning wrong pages or SQL errors, and keeps the cursor
    opaque so the implementation can change.

20. **Why does a cancel return 202 sometimes?**
    Before routing, the cancel is local and synchronous: 200. After routing, only the exchange can confirm it, and a fill may win
    the race. Returning 200 "CANCELLED" would be a lie; 202 with the order as status resource is the honest contract.

---

## Explain it in 60 seconds

"For me a good REST API starts with HTTP semantics used precisely. Resources with stable URIs, methods chosen for their
contract: GET is safe, PUT and DELETE are idempotent, POST is neither. So in a broker, placing an order is a POST with an
Idempotency-Key: the server stores the key with a fingerprint and the response, replays it on retries, answers 409 for a
concurrent duplicate and 422 if the key is reused with another payload, with a unique constraint as backstop. Orders change
asynchronously when fills arrive, so writes require If-Match with an ETag from the version column, and a stale ETag gives 412
instead of a lost update. Status codes are precise: 201 with Location, 202 when the exchange still has to confirm a cancel,
422 for business rejections, 429 with Retry-After. Errors are RFC 9457 Problem Details. Lists use cursor pagination, money is
a decimal string with an ISO currency, timestamps are UTC ISO 8601. The contract is OpenAPI-first with breaking-change checks
in CI, versions are rare and deprecated with Sunset headers. Security means scopes plus object-level checks on every id. And as
a client I use timeouts, a couple of jittered retries only when it is safe, and a circuit breaker."
