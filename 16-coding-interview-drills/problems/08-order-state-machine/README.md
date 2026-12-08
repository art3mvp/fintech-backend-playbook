# 08 · Validate order lifecycle transitions

| Difficulty | Pattern | Target time |
|---|---|---|
| Easy | State machine (enum + transition table), simulation | 15-20 min |

## Problem

`order-service` consumes status events for orders. The Acme Invest lifecycle is:

```mermaid
stateDiagram-v2
    [*] --> NEW
    NEW --> VALIDATED
    NEW --> REJECTED
    NEW --> CANCELLED
    VALIDATED --> ROUTED
    VALIDATED --> REJECTED
    VALIDATED --> CANCELLED
    ROUTED --> PARTIALLY_FILLED
    ROUTED --> FILLED
    ROUTED --> CANCELLED
    ROUTED --> REJECTED
    PARTIALLY_FILLED --> PARTIALLY_FILLED
    PARTIALLY_FILLED --> FILLED
    PARTIALLY_FILLED --> CANCELLED
    FILLED --> [*]
    CANCELLED --> [*]
    REJECTED --> [*]
```

Process events `(orderId, targetStatus)` in order. The first event of an order must be `NEW`. For every
event print `OK` if the transition is allowed (and apply it), or `INVALID (reason)` and leave the state
unchanged. Reasons: `unknown order`, `duplicate NEW`, or `FROM -> TO`. Finally print the state of every order.

## Examples

```
O1 NEW              OK
O1 VALIDATED        OK
O2 NEW              OK
O1 ROUTED           OK
O2 FILLED           INVALID (NEW -> FILLED)
O1 PARTIALLY_FILLED OK
O1 FILLED           OK
O1 CANCELLED        INVALID (FILLED -> CANCELLED)   terminal state
O3 VALIDATED        INVALID (unknown order)
O2 REJECTED         OK
O2 NEW              INVALID (duplicate NEW)
final = {O1=FILLED, O2=REJECTED}
```

## Constraints

- Up to 10^6 events, up to 10^5 orders.

## Hints

<details><summary>Hint 1</summary>
Put the rules in one place (a table), not in a chain of if/else spread through the code.
</details>

<details><summary>Hint 2</summary>
An exhaustive `switch` over an enum in Java 21 fails to compile when a new state is added and not handled.
That is a feature: say so.
</details>

## Approach

- `enum Status` with `allowedNext()` implemented as a switch expression returning an `EnumSet`
  (`EnumSet` is a bit vector: `contains` is O(1) and very cheap).
- `Map<String, Status>` for the current state of each order.
- Result as a sealed interface `Outcome permits Applied, Invalid` and a pattern-matching `switch` to render it.

## Complexity

- O(1) per event, O(orders) space.

## Edge cases to say out loud

- `PARTIALLY_FILLED -> PARTIALLY_FILLED` is valid (another partial fill).
- Terminal states have no outgoing transitions.
- Events for unknown orders: reject (or park them, see follow-ups).

## Follow-up questions

- **Events arrive out of order from Kafka?** Within one partition order is preserved, so key `orders.v1` by
  `orderId`. Across retries, add a per-order sequence number / version and ignore events with a version
  `<=` the stored one.
- **Duplicate events (at-least-once delivery)?** Make transitions idempotent: applying `FILLED` twice should be a
  no-op, not an error. Store the last processed event id per order.
- **Concurrency with two consumers updating the same order?** Optimistic locking: `UPDATE orders SET status=?,
  version=version+1 WHERE id=? AND version=?`, or a DynamoDB `ConditionExpression` on the version.
- **Where do quantities fit?** A real `PARTIALLY_FILLED -> FILLED` check also verifies `filledQty == quantity`.
  The state machine guards the *shape*; invariants on numbers are extra guards.
- **Why not the State design pattern (one class per state)?** With 7 states and no per-state behaviour, a table is
  smaller and easier to review. With rich behaviour per state, sealed classes per state become attractive.

## Expected output of `main`

```text
Example 1:
  O1 NEW OK
  O1 VALIDATED OK
  O2 NEW OK
  O1 ROUTED OK
  O2 FILLED INVALID (NEW -> FILLED)
  O1 PARTIALLY_FILLED OK
  O1 FILLED OK
  O1 CANCELLED INVALID (FILLED -> CANCELLED)
  O3 VALIDATED INVALID (unknown order)
  O2 REJECTED OK
  O2 NEW INVALID (duplicate NEW)
  final={O1=FILLED, O2=REJECTED}
```
