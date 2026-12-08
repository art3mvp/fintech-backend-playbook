# 02 · Idempotent order requests inside a time window

| Difficulty | Pattern | Target time |
|---|---|---|
| Easy | Hash map + FIFO queue for time-based eviction | 15-20 min |

## Problem

Mobile clients of Acme Invest retry `POST /orders` when the network drops, always sending the same
`Idempotency-Key` header. `order-service` must create the order once and treat retries as replays.

Requests arrive with non-decreasing timestamps (seconds). A request is a `DUPLICATE` if a request with the
same key was **accepted** less than `W` seconds before it (`now - acceptedAt < W`). Otherwise it is
`ACCEPT`ed and the key's window starts at `now`. A duplicate does not extend the window.

Also report how many keys you are still tracking at the end - the interviewer wants to see bounded memory.

```java
Verdict submit(Request r)   // record Request(long timestampSec, String idempotencyKey)
```

## Examples

`W = 10`

| t | key | verdict | why |
|---|---|---|---|
| 1 | k1 | ACCEPT | first time |
| 3 | k2 | ACCEPT | first time |
| 5 | k1 | DUPLICATE | accepted at 1, 5 - 1 = 4 < 10 |
| 11 | k1 | ACCEPT | 11 - 1 = 10, window expired |
| 12 | k2 | DUPLICATE | 12 - 3 = 9 < 10 |
| 14 | k1 | DUPLICATE | accepted again at 11 |

At the end only `k1` (accepted at 11) is tracked: `keys tracked: 1`.

`W = 5`: `(0, pay-1) (5, pay-1) (5, pay-1)` → `ACCEPT ACCEPT DUPLICATE`.

## Constraints

- Up to 10^6 requests; timestamps non-decreasing; 1 ≤ W ≤ 86 400.
- Memory must be proportional to the number of keys accepted within the last `W` seconds, not to the total.

## Hints

<details><summary>Hint 1</summary>
A plain `Map<key, acceptedAt>` answers the question. The hard part is forgetting old keys.
</details>

<details><summary>Hint 2</summary>
Because time only moves forward, the accepted requests form a queue ordered by time: the oldest one is
always the next to expire.
</details>

<details><summary>Hint 3</summary>
When you evict from the queue, remove the map entry only if it still belongs to that same acceptance:
`map.remove(key, value)`.
</details>

## Approach

- `Map<String, Long> acceptedAt` for O(1) lookup.
- `ArrayDeque<Request> acceptedLog` in time order.
- On every submit: first evict all log entries with `acceptedAt <= now - W`, then look up the key.

Why evict before the lookup: an expired key must be treated as new, and evicting first makes the lookup a
simple `containsKey`.

## Complexity

- Time: amortised O(1) per request (each accepted request is enqueued and dequeued once).
- Space: O(keys accepted in the last W seconds).

## Edge cases to say out loud

- Boundary `now - acceptedAt == W` → expired (ACCEPT). State the convention before coding.
- Same key, same timestamp → DUPLICATE.
- Duplicates do not refresh the window, otherwise a client retrying forever would never get a new order through.

## Follow-up questions

- **Several `order-service` instances?** In-memory state is per instance; a retry may hit another pod. Move the
  key store to a shared place with an atomic "insert if absent": a DynamoDB conditional put
  (`attribute_not_exists(pk)`) with a TTL attribute, or a unique constraint in Aurora
  (`INSERT ... ON CONFLICT DO NOTHING`). The database's atomicity replaces the map.
- **What do you return for a duplicate?** The original response (same order id, same status code), so the client
  cannot tell a replay from the first call. That means storing the response together with the key.
- **Same key, different payload?** Reject with 422/409: the client reused a key for a different order. Store a hash
  of the request body with the key.
- **Crash between "key stored" and "order created"?** Either do both in one database transaction, or store the key
  with status `IN_PROGRESS` and let retries wait or return 409 until it is `COMPLETED`.
- **Kafka consumer side?** The same idea deduplicates events: key by `eventId`, store processed ids in the same
  transaction as the side effect (inbox pattern).

## Expected output of `main`

```text
Example 1: ACCEPT ACCEPT DUPLICATE ACCEPT DUPLICATE DUPLICATE (keys tracked: 1)
Example 2: ACCEPT ACCEPT DUPLICATE (keys tracked: 1)
```
