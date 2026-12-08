# Zero-downtime schema change rules (order-service)

During a rolling deploy, old and new application versions run at the same time against the
same schema. Every migration must therefore be compatible with BOTH the previous and the new code.

| Change | Safe in one release? | How |
| --- | --- | --- |
| New table | Yes | |
| New nullable column | Yes | Old code ignores it |
| New column NOT NULL | No | Add nullable + default -> backfill -> add NOT NULL later |
| New index on small table | Yes | |
| New index on large table (`orders`, `executions`) | Yes, if concurrent | `CREATE INDEX CONCURRENTLY`, outside a transaction, own file |
| Rename column | No | Expand: add new column, write both, backfill. Contract (later release): read new, drop old |
| Drop column | No | Release N: stop reading/writing it. Release N+1: drop |
| Change type (e.g. widen NUMERIC) | Depends | Widening precision is usually fine; anything that rewrites the table needs a plan |
| Add FK on large table | Careful | Add `NOT VALID`, then `VALIDATE CONSTRAINT` in a later migration |
| Data backfill | Not in schema migration | Batched job, idempotent, resumable |

Checks before opening the PR:

- What locks does each statement take, and for how long on the production table size?
- Does the previous application version still work after this migration?
- Is the rollback a forward fix (new migration), and is it written down?
