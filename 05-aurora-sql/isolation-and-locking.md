# Transactions, isolation, MVCC and locking (PostgreSQL / Aurora PostgreSQL)

The part of SQL that interviewers use to tell seniors from everyone else. Every example is
from Acme Invest. Behaviour described is PostgreSQL's; Aurora PostgreSQL runs the PostgreSQL
engine on top of different storage, so transaction semantics are the same.

---

## 1. ACID, said precisely

| Letter | What it really guarantees | Acme example | What it does NOT give you |
|---|---|---|---|
| **Atomicity** | All statements of a transaction commit, or none do (rollback undoes everything). | Cash reserved + ledger journal + outbox row: all or nothing. | Atomicity across two databases or DB + Kafka. That needs outbox/saga. |
| **Consistency** | Each commit moves the DB from one state that satisfies all *declared* constraints to another. | `CHECK (available >= 0)`, FKs, balanced-journal trigger. | Business rules you never declared. The DB only enforces what you wrote down. |
| **Isolation** | Concurrent transactions behave *as if* they ran in some order, to the degree the isolation level promises. | Two BUY orders on the same cash row. | Full serial behaviour, unless you run SERIALIZABLE. |
| **Durability** | Once COMMIT returns, the change survives a crash. | Aurora acknowledges a commit only once the log records are durably written to its distributed, multi-AZ storage layer. | Survival of a whole region loss (that is Global Database / backups). |

Interview line: *"Consistency is the property the application owns; the database helps only
with the invariants we encode as constraints. That is why I put money invariants in CHECK
constraints and not only in Java."*

---

## 2. The anomalies (learn one Acme example for each)

| Anomaly | Definition | Acme example |
|---|---|---|
| **Dirty read** | Reading another transaction's uncommitted change. | Valuation reads a cash balance that a reservation later rolls back. |
| **Non-repeatable read** | Reading the same row twice in one transaction and getting different values because someone committed in between. | Risk check reads `available = 1000`, later in the same transaction reads `200`. |
| **Phantom** | Re-running a *range* query returns new/removed rows committed by others. | "Count open orders for account X" returns 2, then 3 within the same transaction. |
| **Lost update** | Two transactions read the same value, both write a value computed from it; one write silently overwrites the other. | Two reservations read 1000, both write 200. One reservation vanished (see `CashReservationService`). |
| **Write skew** | Two transactions read an overlapping set, each updates a *different* row, and together they break an invariant neither broke alone. | Rule: a restricted account may hold at most 3 open orders. T1 and T2 both count 2, each inserts one: 4 open orders. No row was written by both, so row locks never conflicted. |

---

## 3. Isolation levels: the SQL standard vs what PostgreSQL actually does

| Level | Standard allows | PostgreSQL actually prevents | Notes |
|---|---|---|---|
| READ UNCOMMITTED | dirty reads | dirty reads (behaves as READ COMMITTED) | PostgreSQL never shows uncommitted data. |
| **READ COMMITTED** (default) | non-repeatable, phantom | dirty reads | Each **statement** sees a fresh snapshot. Lost updates possible with read-modify-write in the app. |
| REPEATABLE READ | phantoms | dirty, non-repeatable, **phantoms**, lost updates (as errors) | It is *snapshot isolation*: one snapshot per **transaction**. Concurrent update of the same row -> `ERROR: could not serialize access due to concurrent update` (SQLSTATE 40001). **Write skew is still possible.** |
| SERIALIZABLE | nothing | all of the above **including write skew** | Serializable Snapshot Isolation (SSI): no extra blocking, it tracks read/write dependencies and aborts one transaction with 40001. You must retry. |

Two things to say out loud:

1. *"Higher isolation in PostgreSQL does not mean more locking; it means more transactions
   aborted with serialization failures. So choosing REPEATABLE READ or SERIALIZABLE is a
   commitment to retry the whole transaction."*
2. *"Aurora DSQL is different again: it runs at PostgreSQL REPEATABLE READ with optimistic
   concurrency, so conflicts surface at commit and the client must retry."* (Check the DSQL
   docs for the current rules.)

### READ COMMITTED and the conditional UPDATE (verified on PostgreSQL 16)

```sql
-- T1                                              -- T2 (starts while T1 is open)
BEGIN;
UPDATE cash_balances SET available = available - 800, reserved = reserved + 800
WHERE account_id = :a AND currency = 'EUR' AND available >= 800;   -- UPDATE 1
                                                   UPDATE cash_balances SET ... same ...
                                                   -- blocks on T1's row lock
COMMIT;
                                                   -- wakes up, RE-EVALUATES the WHERE on the
                                                   -- new row version (200 >= 800 is false)
                                                   -- UPDATE 0
```

Under READ COMMITTED a blocked UPDATE/DELETE/SELECT FOR UPDATE re-checks its WHERE clause
against the latest committed row version before acting. That is why the single conditional
UPDATE is race-free without explicit locks. Under REPEATABLE READ the same T2 fails with
`could not serialize access due to concurrent update` instead (also verified).

### Fixing write skew (the "max 3 open orders" rule)

Options, from simplest:

1. **Materialise the conflict**: lock a common parent row first,
   `SELECT 1 FROM accounts WHERE account_id = :a FOR UPDATE`, then count and insert.
   All transactions for that account now serialise on that row.
2. **Turn it into a constraint**: keep `open_order_count` on the account row with
   `CHECK (open_order_count <= 3)` and update it atomically (`SET open_order_count = open_order_count + 1`).
3. **SERIALIZABLE** for that transaction, plus a retry loop on SQLSTATE 40001.
4. **Exclusion/unique constraints** when the rule fits (e.g. one active withdrawal per account:
   a partial unique index `ON withdrawals (account_id) WHERE status = 'PENDING'`).

---

## 4. MVCC in PostgreSQL (how the snapshot magic works)

- Every row version (tuple) carries `xmin` (the transaction that created it) and `xmax` (the
  transaction that deleted or replaced it). An UPDATE does not overwrite: it writes a **new
  tuple** and stamps the old one with `xmax`.
- A **snapshot** says which transaction ids count as committed for you. A tuple is visible if
  its `xmin` is committed-in-your-snapshot and its `xmax` is not.
- Consequences:
  - **Readers never block writers and writers never block readers.** Only writer-vs-writer on
    the same row waits.
  - Old tuples pile up as **dead tuples** until **VACUUM** reclaims the space. Autovacuum does
    this in the background.
  - A **long-running transaction** (or an idle-in-transaction session, or a long query on a
    replica that holds back cleanup) keeps an old snapshot alive, so vacuum cannot remove
    anything newer than it: **bloat**, slower scans, bigger indexes. Set
    `idle_in_transaction_session_timeout` and `statement_timeout`, and alert on oldest
    transaction age.
  - **HOT updates** (heap-only tuples): if no indexed column changes and the page has room,
    the new version stays on the same page and indexes are not touched. Reason to avoid
    indexing columns that change often (e.g. `updated_at`) and to leave `fillfactor` room on
    hot-update tables like `cash_balances`.
  - **Transaction-id wraparound**: ids are 32-bit; vacuum must "freeze" old tuples. If it
    falls far behind, PostgreSQL eventually stops accepting writes to protect data. Monitor
    `age(datfrozenxid)`.

---

## 5. Locking toolbox

### Row locks

| Clause | Blocks | Use |
|---|---|---|
| `FOR UPDATE` | other FOR UPDATE / FOR NO KEY UPDATE / FOR SHARE / FOR KEY SHARE, and UPDATE/DELETE | You will update or delete the row, or you need a serialisation point. |
| `FOR NO KEY UPDATE` | same as above except FOR KEY SHARE | Taken automatically by UPDATEs that do not change key columns; lets FK checks of child inserts proceed. |
| `FOR SHARE` | writers | Rarely needed; "nobody may change this row until I commit". |
| `FOR KEY SHARE` | deletes / key changes | Taken implicitly by FK checks when you insert a child row (inserting a `trade` key-share-locks its `order`). |

Modifiers:

- **`NOWAIT`**: error immediately if the row is locked. Good for interactive requests
  ("order is being processed, try again") instead of a blocked thread.
- **`SKIP LOCKED`**: silently skip locked rows. It turns a table into a work queue: many
  workers each grab a different batch (see `OutboxPoller`). It intentionally gives an
  inconsistent view, so use it only for queue-like consumption, never for reports or checks.
- **`SET LOCAL lock_timeout = '2s'`**: bounded wait for every lock in this transaction.

### Table locks you hit without asking

DDL takes heavy locks. `ALTER TABLE` usually needs `ACCESS EXCLUSIVE`, which conflicts with
everything, including plain SELECT. The dangerous part is the **lock queue**: if a long
transaction holds even a weak lock, the ALTER waits, and **every new query on the table queues
behind the ALTER**. That is how a one-second migration causes a full outage. Always run DDL
with a short `lock_timeout` and retry (see `V2__orders_add_time_in_force.sql`).

### Advisory locks

Application-defined locks on an arbitrary 64-bit key; the database only arbitrates.

```sql
-- Only one instance runs the end-of-day position snapshot for a given date.
SELECT pg_try_advisory_xact_lock(hashtextextended('eod-snapshot:2026-12-08', 0));
-- true  -> we own it until COMMIT/ROLLBACK
-- false -> another instance is running it; skip
```

- Prefer the **`_xact_`** variants: released automatically at transaction end. Session-level
  locks survive the transaction and leak easily with connection pools.
- Behind **RDS Proxy** or PgBouncer in transaction mode, session-level advisory locks are
  unsafe (your next transaction may run on another server connection); RDS Proxy pins the
  session in some cases, which defeats multiplexing. Check the "avoiding pinning" docs.
- Typical uses: singleton jobs (scheduler leader), serialising work per business key without a
  row to lock (e.g. "first deposit for a customer whose account row does not exist yet").

---

## 6. Optimistic vs pessimistic locking

| | Optimistic (`@Version`) | Pessimistic (`SELECT ... FOR UPDATE`) |
|---|---|---|
| Mechanism | `UPDATE ... SET version = v+1 WHERE id = ? AND version = v`; 0 rows -> conflict exception | Row lock taken at read, held until commit |
| Cost when no conflict | Near zero | Lock bookkeeping, blocked readers-for-update |
| Cost on conflict | Whole unit of work is redone (or user sees "data changed, reload") | Waiting; possible deadlocks |
| Works across user think-time | **Yes** (version travels to the UI and back, e.g. `If-Match: "v7"`) | No, never hold a lock while waiting for a human |
| Best for | Low contention, long/interactive edits (account settings, order amend from the UI) | High contention, short critical sections (cash balance, fills on a hot order) |
| Acme | Amend a LIMIT order from the app; reject if the order moved since the user loaded it | Execution-service applying a fill while a cancel arrives |

Third option, often the best: **no read at all**, a single conditional UPDATE or
`INSERT ... ON CONFLICT` that the database evaluates atomically.

---

## 7. Deadlocks

```text
T1: UPDATE cash_balances ... WHERE account_id = A   (locks A)
T2: UPDATE cash_balances ... WHERE account_id = B   (locks B)
T1: UPDATE cash_balances ... WHERE account_id = B   (waits for T2)
T2: UPDATE cash_balances ... WHERE account_id = A   (waits for T1)  -> cycle
```

PostgreSQL checks for cycles after `deadlock_timeout` and aborts one transaction with
`ERROR: deadlock detected` (SQLSTATE 40P01). The other proceeds.

Avoidance, in order of effectiveness:

1. **Consistent lock order.** For a transfer between two accounts, always lock the lower
   `account_id` first: `SELECT ... WHERE account_id IN (:a, :b) ORDER BY account_id FOR UPDATE`.
   Same for batch updates: sort the ids before updating.
2. **Short transactions.** No remote calls (HTTP, Kafka waits) while holding locks.
3. **Lock the aggregate root first** (the order, the account) before children.
4. **Fewer statements**: one set-based statement instead of N row-by-row updates.
5. **Retry** 40P01 and 40001 at the *transaction boundary* (outside the `@Transactional`
   method, because the transaction is already dead), with a small jittered backoff and a cap.

```java
// Retry wrapper around a @Transactional service call (must be OUTSIDE the transaction).
public <T> T inTransactionWithRetry(Supplier<T> work) {
    for (int attempt = 1; ; attempt++) {
        try {
            return work.get();                       // calls the @Transactional proxy
        } catch (ConcurrencyFailureException e) {
            // Spring's common parent of PessimisticLockingFailureException (deadlock 40P01,
            // serialization failure 40001, lock timeout) and OptimisticLockingFailureException (@Version).
            if (attempt == 3) throw e;
            sleepQuietly(Duration.ofMillis(20L * attempt + ThreadLocalRandom.current().nextInt(20)));
        }
    }
}
```

Only retry operations that are safe to repeat (idempotent by design, like
`reserveForOrder`, which dedupes on the order id).
