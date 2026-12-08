# Idempotency keys for POST: full design

> Code: [`IdempotencyFilter`](snippets/order-service/src/main/java/com/acme/invest/order/idempotency/IdempotencyFilter.java),
> [`IdempotencyStore`](snippets/order-service/src/main/java/com/acme/invest/order/idempotency/IdempotencyStore.java),
> [`V2__idempotency_keys.sql`](snippets/order-service/src/main/resources/db/migration/V2__idempotency_keys.sql),
> backstop in [`V1__orders.sql`](snippets/order-service/src/main/resources/db/migration/V1__orders.sql),
> tests in [`IdempotencyIntegrationTest`](snippets/order-service/src/test/java/com/acme/invest/order/idempotency/IdempotencyIntegrationTest.java).

## 1. The problem

A customer taps "Buy 10 AAPL". The request reaches `order-service`, the order is created, and the response is lost (mobile
network drop, gateway timeout, app killed). The client cannot know whether the order exists. Its options without help
from the server:
- do not retry: maybe no order, the customer thinks they bought;
- retry: maybe **two** orders, the customer bought twice. In a broker this is a real financial loss and a complaint.

The network gives "at most once" or "at least once". We want **effectively once**: at-least-once delivery from the
client plus deduplication on the server. That is what the key provides.

## 2. Standards status

- Header name and semantics: IETF `draft-ietf-httpapi-idempotency-key-header`. Still an **Internet-Draft** (revision -09,
  November 2026, when this was written), intended for Standards Track; not an RFC. Widely used in practice (payment
  APIs popularized it).
- The draft's error guidance, which this design follows: missing key on an endpoint that requires it -> **400**;
  key reused with a different payload -> **422**; a request with the same key still being processed -> **409**.
- `Idempotent-Replayed: true` on replays is a common convention, not a standard. Document it.

## 3. Contract (what clients must do)

1. Generate a **unique key per logical operation**, not per HTTP attempt. UUIDv4 is fine. Persist it with the pending
   action on the device so that a retry after an app restart reuses it.
2. Retry with **the same key and byte-identical body**.
3. On 409: wait (Retry-After) and retry with the same key. On 422: you have a bug, use a new key for a new operation.
   On 5xx / timeout: retry with the same key. On 400/401/403: fix the request; the key was not consumed.
4. Keys are scoped to the caller and remembered for 24 hours. After that a retry is treated as a new request (the order
   uniqueness backstop still protects the order case).

## 4. Server design

### 4.1 Data model

```sql
PRIMARY KEY (principal, idem_key)
request_hash, http_method, request_path      -- fingerprint of the first request
status IN ('IN_PROGRESS','COMPLETED')
locked_until                                 -- lease for IN_PROGRESS
response_status, response_headers, response_body
created_at, expires_at
```

Decisions and why:
- **Scope by principal**: keys are client-generated, so two customers can collide (bad RNG, a buggy SDK using a constant).
  Scoping by authenticated subject (or `client_id + subject` for partner APIs) means they never see each other's responses.
  It also prevents an attacker replaying someone else's key to read their stored response.
- **Fingerprint** = SHA-256 of method + path + raw body. Detects misuse (same key, different order) -> 422 instead of
  silently returning a response for a different request. Raw bytes are fine when clients retry the exact bytes; if they
  re-serialize, canonicalize (RFC 8785 JSON Canonicalization Scheme) before hashing.
- **Store the full response** (status, whitelisted headers, body), not just "seen it". A retry must get the same answer
  (same orderId, same Location) to continue its flow. Replaying a generic "duplicate" error forces clients to go and search.
- **Expiry** (`expires_at`): storage is not free and keys are meant for retries, which happen within minutes. 24 h covers
  offline phones and batch retries. Purge with a batched job; with DynamoDB, use the native TTL attribute instead.
- **Lease** (`locked_until`): if the instance executing the request dies, the row would be IN_PROGRESS forever. After the
  lease, a retry can take over atomically (conditional UPDATE). The lease must exceed the worst-case request duration.

### 4.2 Flow

```mermaid
flowchart TD
  A[POST with Idempotency-Key] --> B{key present and well-formed?}
  B -- no --> E400[400 problem]
  B -- yes --> C[fingerprint = sha256 method+path+body]
  C --> D["INSERT (principal,key,IN_PROGRESS) ON CONFLICT DO NOTHING"]
  D -- inserted --> X[execute request]
  D -- conflict --> F[SELECT existing row]
  F --> G{fingerprint equal?}
  G -- no --> E422[422 key reused]
  G -- yes --> H{status}
  H -- COMPLETED --> R[replay stored status, headers, body + Idempotent-Replayed]
  H -- IN_PROGRESS, lease valid --> E409[409 + Retry-After]
  H -- IN_PROGRESS, lease expired --> T{conditional UPDATE wins takeover?}
  T -- yes --> X
  T -- no --> E409
  X --> S{response status replayable? 2xx or 422}
  S -- yes --> K[UPDATE row: COMPLETED + response]
  S -- no --> L[DELETE row: client may retry]
```

### 4.3 Concurrent duplicates

The race: two identical requests (double tap, or a retry fired while the first is still running) hit two instances.
- A "SELECT then INSERT" check in application code lets both through. The **unique primary key** is what serializes them:
  `INSERT ... ON CONFLICT DO NOTHING` returns 1 row for exactly one of them.
- The loser sees IN_PROGRESS and returns **409 + Retry-After**. Alternative: block and wait until the first completes
  (poll the row for up to N seconds) and then replay. Nicer for the client, but it holds a server thread and a connection
  per waiting duplicate; with virtual threads the thread cost is low, but the connection-pool cost is not. 409 is simpler
  and is what the draft suggests.
- The IN_PROGRESS row is committed **immediately** (own transaction), so the duplicate sees it while the first request is
  still running. If you insert it inside the business transaction, the duplicate blocks on the uncommitted unique-index entry
  (PostgreSQL waits for the first transaction to finish), which can work, but couples the idempotency record to a long DB
  transaction and to whatever remote calls happen inside it.

### 4.4 Which outcomes are stored and replayed

| First outcome | Store? | Why |
|---|---|---|
| 201 / 200 / 202 | yes | The operation happened. A retry must see the same result. |
| 422 business rejection | yes | The same request was evaluated and refused. Re-evaluating later could succeed (buying power changed) and surprise the client that already showed "rejected". The client must use a new key to try again. |
| 400 / 401 / 403 / 404 | no, release | Nothing executed; the client fixes the request. (If you stored 400, the corrected body would then hit 422 "key reused".) |
| 409 / 429 | no, release | Transient. |
| 5xx / exception / timeout | no, release | Outcome unknown to the client; it must be able to retry with the same key. The backstop protects against "it actually committed". |

### 4.5 The atomicity gap and the backstop

The idempotency row and the business data live in separate transactions in this design. Failure windows:
1. Business transaction commits (order created), then the instance dies before `complete()`. The row stays IN_PROGRESS;
   after the lease, a retry takes over and executes again.
2. `complete()` itself fails (DB blip). Same situation.

Defence in depth: the order service stores the key on the order row with a **unique index on
`(account_id, idempotency_key)`**. The second execution hits the constraint, and the service maps that to "return the
existing order" (idempotent create). So the worst case is a correct response built a second time, never a second order.

Alternative designs:
- **Same transaction** for idempotency row + business writes (+ outbox): atomic, no gap, simplest correctness argument when
  the operation is local to one database. Implement it in the application service (not a servlet filter) because it must
  share the transaction. The trade-off: replaying needs the response, so either store it in the same transaction (you must
  build it before commit) or re-render it from the stored business entity.
- **Natural idempotency** where the domain has a client reference: e.g. `clientOrderId` unique per account (the FIX
  protocol's ClOrdID concept). Then the key *is* the business key and the backstop is the primary mechanism.
- **DynamoDB**: `PutItem` with `attribute_not_exists(pk)` as the claim, `UpdateItem` with a condition on status for the
  completion, TTL attribute for expiry. Same algorithm, different primitives.

### 4.6 Other details

- Validate the key format (length, visible ASCII). Cap the request body size you buffer for hashing (413).
- The filter must run **after authentication** (it needs the principal) and **outside** the DispatcherServlet (it needs the
  final bytes). That is why it is a servlet filter registered after the Spring Security chain.
- Replays should return the **same status** as the original (201, not 200), so client code paths are identical.
- Metrics: count replays, 409s and 422s per client id. A spike in 422 means a client bug; a spike in replays means a
  network or timeout problem upstream.
- Do not require keys on GET/PUT/DELETE: they are idempotent by definition. Do require them on every POST that creates
  or moves money/securities, and on action endpoints that are not naturally idempotent.

## 5. Client side

- Generate the key when the user confirms the action, persist it with the pending request, delete it on a definitive
  answer. A key generated inside the retry loop is a common bug: every attempt looks new.
- Service-to-service: derive the key deterministically from the business id (`"route-" + orderId` in
  [`ExecutionClient`](snippets/order-service/src/main/java/com/acme/invest/order/client/ExecutionClient.java)). After a
  restart, the consumer re-processing the same Kafka message will send the same key, so the downstream deduplicates.
- With a key, POST becomes safe to retry on timeouts and 5xx, and 409 "in progress" is retryable too.

## 6. Interview soundbites

- "Idempotent means the effect, not the response: a replay returns the stored response, not a 'duplicate' error."
- "The unique constraint is the concurrency control; application checks are an optimization."
- "I store 2xx and business 422s, I release on 5xx so the client can retry, and I keep a uniqueness backstop on the order
  table for the crash window between business commit and recording the response."
