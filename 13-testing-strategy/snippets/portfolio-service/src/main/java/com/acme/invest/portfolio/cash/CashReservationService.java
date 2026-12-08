package com.acme.invest.portfolio.cash;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * Reserves cash for a buy order. The check and the update are ONE conditional UPDATE, so the
 * database serialises concurrent reservations on the row lock. In PostgreSQL under READ COMMITTED,
 * a second UPDATE blocked on the same row re-evaluates its WHERE clause against the committed
 * row after the first transaction commits, so "balance - reserved >= amount" can never be true
 * for two reservations that together exceed the balance.
 *
 * <p>The tempting alternative (SELECT available; if enough then UPDATE) is a check-then-act race:
 * two threads both read 1000, both reserve 600. CashReservationConcurrencyIT proves the difference.
 */
@Service
public class CashReservationService {

    private final JdbcClient jdbc;

    public CashReservationService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public boolean reserve(String accountId, String orderId, String currency, BigDecimal amount) {
        // 1) idempotency: a retried request for the same order must not reserve twice
        int newReservation = jdbc.sql("""
                        INSERT INTO cash_reservations (order_id, account_id, currency, amount)
                        VALUES (:orderId, :accountId, :currency, :amount)
                        ON CONFLICT (order_id) DO NOTHING
                        """)
                .param("orderId", orderId).param("accountId", accountId)
                .param("currency", currency).param("amount", amount)
                .update();
        if (newReservation == 0) {
            return true; // already reserved by an earlier attempt (a real service would compare amounts)
        }
        // 2) atomic check-and-reserve
        int updated = jdbc.sql("""
                        UPDATE cash_balances
                           SET reserved = reserved + :amount
                         WHERE account_id = :accountId AND currency = :currency
                           AND balance - reserved >= :amount
                        """)
                .param("amount", amount).param("accountId", accountId).param("currency", currency)
                .update();
        if (updated == 0) {
            // insufficient funds: undo step 1 by rolling back the whole transaction
            throw new InsufficientFundsException(accountId, amount);
        }
        return true;
    }

    /** Deliberately broken version, kept only to show what the concurrency test catches. */
    @Transactional
    public boolean reserveNaively(String accountId, String orderId, String currency, BigDecimal amount) {
        var available = jdbc.sql("SELECT balance - reserved FROM cash_balances WHERE account_id = :a AND currency = :c")
                .param("a", accountId).param("c", currency)
                .query(BigDecimal.class).single();
        if (available.compareTo(amount) < 0) {
            return false;
        }
        // RACE: another transaction may have reserved between the SELECT above and this UPDATE
        jdbc.sql("UPDATE cash_balances SET reserved = reserved + :amount WHERE account_id = :a AND currency = :c")
                .param("amount", amount).param("a", accountId).param("c", currency)
                .update();
        return true;
    }

    public static class InsufficientFundsException extends RuntimeException {
        public InsufficientFundsException(String accountId, BigDecimal amount) {
            super("Insufficient funds on " + accountId + " for " + amount.toPlainString());
        }
    }
}
