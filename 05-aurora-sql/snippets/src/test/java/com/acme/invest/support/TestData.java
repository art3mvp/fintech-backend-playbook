package com.acme.invest.support;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.math.BigDecimal;
import java.util.UUID;

/** Builds consistent fixtures through SQL (including a balanced opening DEPOSIT journal). */
public final class TestData {

    private TestData() {
    }

    public static UUID accountWithCash(JdbcClient jdbc, BigDecimal eur) {
        var accountId = UUID.randomUUID();
        jdbc.sql("INSERT INTO accounts (account_id, customer_id, country, base_currency) VALUES (?, ?, 'ES', 'EUR')")
                .params(accountId, UUID.randomUUID()).update();
        jdbc.sql("""
                INSERT INTO ledger_accounts (account_id, kind, currency)
                VALUES (?, 'CUSTOMER_CASH_AVAILABLE', 'EUR'), (?, 'CUSTOMER_CASH_RESERVED', 'EUR')
                """).params(accountId, accountId).update();
        jdbc.sql("""
                INSERT INTO ledger_accounts (account_id, kind, currency) VALUES (NULL, 'CLIENT_MONEY_BANK', 'EUR')
                ON CONFLICT ON CONSTRAINT uq_ledger_account DO NOTHING
                """).update();

        var journalId = UUID.randomUUID();
        jdbc.sql("INSERT INTO journal_entries (journal_id, journal_type, reference_type, reference_id) VALUES (?, 'DEPOSIT', 'PAYMENT', ?)")
                .params(journalId, UUID.randomUUID()).update();
        jdbc.sql("""
                INSERT INTO postings (journal_id, ledger_account_id, currency, amount)
                SELECT ?, ledger_account_id, 'EUR', ? FROM ledger_accounts
                WHERE account_id IS NULL AND kind = 'CLIENT_MONEY_BANK' AND currency = 'EUR'
                UNION ALL
                SELECT ?, ledger_account_id, 'EUR', ? FROM ledger_accounts
                WHERE account_id = ? AND kind = 'CUSTOMER_CASH_AVAILABLE'
                """).params(journalId, eur, journalId, eur.negate(), accountId).update();

        jdbc.sql("INSERT INTO cash_balances (account_id, currency, available) VALUES (?, 'EUR', ?)")
                .params(accountId, eur).update();
        return accountId;
    }

    public static UUID instrument(JdbcClient jdbc) {
        var id = UUID.randomUUID();
        var isin = "XS" + String.format("%09d", Math.abs(id.getLeastSignificantBits() % 1_000_000_000L)) + "0";
        jdbc.sql("INSERT INTO instruments (instrument_id, isin, symbol, mic, currency) VALUES (?, ?, 'ACME', 'XETR', 'EUR')")
                .params(id, isin).update();
        return id;
    }
}
