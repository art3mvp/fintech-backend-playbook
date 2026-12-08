---
name: write-flyway-migration
description: >-
  Creates a new Flyway SQL migration for order-service with the next free version number and
  our zero-downtime rules. Use when adding or changing tables, columns, indexes or constraints
  in the order database, or when a task says "schema change", "new column" or "migration".
license: Proprietary - Acme Invest internal
metadata:
  owner: order-team
  version: "1.2"
---

# Write a Flyway migration

Migrations in `src/main/resources/db/migration/` run automatically on deploy in every
environment. A bad migration is a production incident that cannot be rolled back by redeploying.

## Steps

1. **Never edit an existing migration** that is on `main`. Flyway stores checksums; editing one
   breaks every environment where it already ran. A hook blocks this anyway.
2. Get the next version and a valid file name by running the script (do not guess the number):
   `scripts/next-migration-version.sh "<short description>"`
   It prints a path like `src/main/resources/db/migration/V13__add_order_expiry.sql`.
3. Read `references/zero-downtime-rules.md` and classify the change:
   - **Additive** (new table, nullable column, new index): one migration is fine.
   - **Destructive or rename** (drop/rename column, NOT NULL on existing column, type change):
     use expand/contract across releases. Write ONLY the expand step now and add the contract
     step as a TODO in the PR description.
4. Write the SQL following the conventions below.
5. Run `./mvnw -q verify -Dtest=FlywayMigrationIT` (applies all migrations to a Testcontainers
   PostgreSQL) and paste the result.
6. In your final message include: the file path, the classification (additive / expand step),
   lock and duration risk on large tables, and the rollback approach (usually a forward fix).

## Conventions

- Types: amounts `NUMERIC(19,4)`, quantities `NUMERIC(19,6)`, currency `CHAR(3)`, ISIN `CHAR(12)`,
  timestamps `TIMESTAMPTZ`, ids `UUID`.
- Name constraints and indexes explicitly: `pk_<table>`, `fk_<table>_<ref>`, `ix_<table>_<cols>`,
  `ck_<table>_<rule>`.
- Indexes on existing large tables: `CREATE INDEX CONCURRENTLY` in its own migration file that
  starts with the comment `-- flyway:executeInTransaction=false` (check the Flyway docs for the
  current script-config mechanism in our version).
- New NOT NULL column: add it nullable with a default, backfill in batches in application code or a
  separate migration, then add the constraint later.
- No data fixes mixed with schema changes in the same file.
- No `DROP` of anything in the same release as the code that stops using it.

## Example (additive)

```sql
-- V13__add_order_expiry.sql
ALTER TABLE orders ADD COLUMN expires_at TIMESTAMPTZ NULL;
COMMENT ON COLUMN orders.expires_at IS 'GTD orders: end of validity in UTC; NULL = good till cancelled';
```
