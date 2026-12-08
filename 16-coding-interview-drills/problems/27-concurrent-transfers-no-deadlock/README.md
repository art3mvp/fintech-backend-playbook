# 27 · Thread-safe account transfers without deadlock

| Difficulty | Pattern | Target time |
|---|---|---|
| Hard | Concurrency: per-object locks with global lock ordering | 30-35 min |

## Problem

Implement `transfer(from, to, amount)` for in-memory cash accounts used by a simulator of `portfolio-service`.
Many threads call it at the same time. Requirements:

- No lost updates, no negative balances, total money conserved.
- **No deadlock**, including when `A → B` and `B → A` run concurrently.
- Transfers between unrelated accounts must not block each other (no global lock).
- Reject non-positive amounts, transfers to the same account, and insufficient funds.

```java
TransferResult transfer(Account from, Account to, BigDecimal amount)   // sealed: Done | Rejected(reason)
```

## Examples

The `main` runs three checks (individual outcomes are non-deterministic, the invariants are not):

1. 10 000 `A→B 1.00` and 10 000 `B→A 1.00` on virtual threads, both accounts with 1 000 000.00: finishes,
   and both balances are back to 1 000 000.00.
2. 20 000 random transfers among 4 accounts of 1 000.00: total stays 4 000.00, no negative balance.
3. Validation: same account, negative amount, insufficient funds → `Rejected`.

## Constraints

- Up to 10^5 accounts and many concurrent callers.

## Hints

<details><summary>Hint 1</summary>
Locking `from` then `to` deadlocks: thread 1 holds A and waits for B, thread 2 holds B and waits for A.
</details>

<details><summary>Hint 2</summary>
Deadlock needs a circular wait. If every thread acquires locks in the same global order, a cycle is impossible.
</details>

<details><summary>Hint 3</summary>
The balance check must happen *inside* the locks (check-then-act).
</details>

## Approach

```mermaid
sequenceDiagram
    participant T1 as Thread 1: A -> B
    participant T2 as Thread 2: B -> A
    participant LA as lock(A)
    participant LB as lock(B)
    T1->>LA: lock (A < B, so A first)
    T2->>LA: lock (also A first) - waits
    T1->>LB: lock
    T1->>T1: check funds, move money
    T1->>LB: unlock
    T1->>LA: unlock
    T2->>LA: acquired
    T2->>LB: lock, transfer, unlock both
```

- One `ReentrantLock` per account; order the two accounts by id (any unique, stable key) and lock in that order.
- Nested `try/finally` so both locks are released on every path, including the early `return` for insufficient
  funds.
- `ReentrantLock` rather than `synchronized`: on JDK 21 a virtual thread that blocks inside `synchronized` pins
  its carrier thread; `ReentrantLock` does not. It also offers `tryLock(timeout)`.
- Balances are `BigDecimal`, compared with `compareTo`.

## Complexity

- O(1) per transfer plus lock contention; memory O(accounts).

## Edge cases to say out loud

- `from == to`: reject (with a non-reentrant lock it would deadlock on itself).
- Equal ids for different objects: the ordering key must be unique; fall back to `System.identityHashCode` plus a
  tie-breaking global lock if it is not.
- Reading a total while transfers run is not a consistent snapshot unless you lock all accounts (in id order).

## Follow-up questions

- **Alternatives to lock ordering?** `tryLock` with timeout and retry with random back-off (avoids deadlock, may
  livelock); a single-writer actor per account; or a global lock (simple, no parallelism).
- **In a real service with a database?** The database is the lock: one transaction that updates both rows with
  `SELECT ... FOR UPDATE` in id order (same deadlock rule applies to row locks!), or a conditional update
  `UPDATE accounts SET balance = balance - :amt WHERE id = :from AND balance >= :amt`. DynamoDB:
  `TransactWriteItems` with a condition expression on the balance.
- **Across services / databases?** No distributed lock: use a saga (debit, then credit, compensate on failure) with
  idempotent steps and an outbox to publish events reliably.
- **Idempotency:** a client retry must not move the money twice: transfer id as idempotency key (problem 02).
- **How do you test concurrency code?** Invariant checks under stress (like `main`), many iterations, plus tools
  like jcstress for low-level races; and keep the critical section small enough to reason about.

## Expected output of `main`

```text
opposite-direction storm: A=1000000.00 B=1000000.00 (finished, no deadlock)
random storm: total before=4000.00 after=4000.00 conserved=true anyNegative=false
A->A: Rejected[reason=same account]
A->B -5.00: Rejected[reason=amount must be positive]
ACC-1->ACC-2 1e9: Rejected[reason=insufficient funds]
```
