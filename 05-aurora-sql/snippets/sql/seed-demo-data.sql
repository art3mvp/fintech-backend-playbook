-- Demo data for running queries.sql and explain-before-after.sql locally
-- (psql against a Testcontainers / docker PostgreSQL 16 with V1..V5 applied).
-- 2,000 accounts, 200 instruments, 1,000,000 orders, ~90k trades, 200 days of prices.
-- Not a Flyway migration: never ship synthetic data in db/migration.

INSERT INTO accounts (account_id, customer_id, country, base_currency)
SELECT gen_random_uuid(), gen_random_uuid(), (ARRAY['ES', 'DE', 'FR', 'IT', 'NL'])[1 + g % 5], 'EUR'
FROM generate_series(1, 2000) g;

INSERT INTO instruments (instrument_id, isin, symbol, mic, currency)
SELECT gen_random_uuid(),
       'XS' || lpad(g::text, 9, '0') || (g % 10),
       'SYM' || g, 'XETR', 'EUR'
FROM generate_series(1, 200) g;

INSERT INTO cash_balances (account_id, currency, available)
SELECT account_id, 'EUR', 10000 FROM accounts;

-- 1M orders spread over ~1 year; ~3% still open.
WITH a AS (SELECT array_agg(account_id) ids FROM accounts),
     i AS (SELECT array_agg(instrument_id) ids FROM instruments)
INSERT INTO orders (order_id, account_id, instrument_id, client_ref, side, order_type,
                    quantity, limit_price, currency, status, created_at)
SELECT gen_random_uuid(), a.ids[1 + g % 2000], i.ids[1 + g % 200], 'c-' || g,
       CASE WHEN g % 2 = 0 THEN 'BUY' ELSE 'SELL' END,
       'LIMIT', 1 + (g % 50), 10 + (g % 300), 'EUR',
       CASE WHEN g % 33 = 0 THEN 'ROUTED' WHEN g % 10 = 0 THEN 'CANCELLED' ELSE 'FILLED' END,
       now() - (g % 365) * interval '1 day' - (g % 86400) * interval '1 second'
FROM generate_series(1, 1000000) g, a, i;

-- Fills for recent FILLED orders (only the months that have partitions).
INSERT INTO trades (trade_id, order_id, account_id, instrument_id, side, quantity, price,
                    currency, exec_id, executed_at)
SELECT gen_random_uuid(), o.order_id, o.account_id, o.instrument_id, o.side, o.quantity,
       o.limit_price, o.currency, 'X-' || o.order_id, o.created_at + interval '2 seconds'
FROM orders o
WHERE o.status = 'FILLED' AND o.created_at >= '2026-11-01';

-- Positions derived from the fills (net bought quantity, average buy price).
INSERT INTO positions (account_id, instrument_id, quantity, avg_cost, cost_currency)
SELECT account_id, instrument_id, net_qty, avg_buy, 'EUR'
FROM (SELECT account_id, instrument_id,
             SUM(CASE side WHEN 'BUY' THEN quantity ELSE -quantity END) AS net_qty,
             SUM(quantity * price) FILTER (WHERE side = 'BUY')
               / NULLIF(SUM(quantity) FILTER (WHERE side = 'BUY'), 0) AS avg_buy
      FROM trades GROUP BY account_id, instrument_id) t
WHERE net_qty > 0 AND avg_buy IS NOT NULL;

-- Daily marks per instrument.
INSERT INTO instrument_prices (instrument_id, as_of, price, currency)
SELECT i.instrument_id, d, round((50 + random() * 100)::numeric, 6), 'EUR'
FROM instruments i
CROSS JOIN generate_series(now() - interval '200 days', now(), interval '1 day') d;

ANALYZE;

-- Ledger: house bank account + per-customer buckets, and an opening DEPOSIT journal that
-- matches the 10,000 EUR projection above (so the reconciliation query returns no rows).
INSERT INTO ledger_accounts (account_id, kind, currency) VALUES (NULL, 'CLIENT_MONEY_BANK', 'EUR');
INSERT INTO ledger_accounts (account_id, kind, currency)
SELECT a.account_id, k.kind, 'EUR'
FROM accounts a CROSS JOIN (VALUES ('CUSTOMER_CASH_AVAILABLE'), ('CUSTOMER_CASH_RESERVED')) k(kind);

CREATE TEMP TABLE deposits AS
SELECT gen_random_uuid() AS journal_id, account_id FROM accounts;

INSERT INTO journal_entries (journal_id, journal_type, reference_type, reference_id)
SELECT journal_id, 'DEPOSIT', 'PAYMENT', gen_random_uuid() FROM deposits;

INSERT INTO postings (journal_id, ledger_account_id, currency, amount)
SELECT d.journal_id, bank.ledger_account_id, 'EUR', 10000          -- debit: bank asset up
FROM deposits d
CROSS JOIN (SELECT ledger_account_id FROM ledger_accounts
            WHERE account_id IS NULL AND kind = 'CLIENT_MONEY_BANK') bank
UNION ALL
SELECT d.journal_id, la.ledger_account_id, 'EUR', -10000           -- credit: liability up
FROM deposits d
JOIN ledger_accounts la ON la.account_id = d.account_id AND la.kind = 'CUSTOMER_CASH_AVAILABLE';

ANALYZE;
