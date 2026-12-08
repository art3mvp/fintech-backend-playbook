package com.acme.invest.portfolio.cash;

import com.acme.invest.common.money.Money;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Corrected version of AI example #3 (see verification.md).
 *
 * The AI draft did "read balance -> if enough -> write balance - amount". Two BUY orders arriving
 * at the same time both read 1,000 EUR, both pass the check, and the account ends up reserving
 * 1,600 EUR against 1,000 EUR of cash. Here the check and the write are ONE conditional UPDATE,
 * so the database serialises them on the row lock and the second one simply matches 0 rows.
 */
@Service
public class CashReservationService {

    private final JdbcTemplate jdbc;

    public CashReservationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void reserve(UUID orderId, UUID accountId, Money amount) {
        if (amount.isNegative() || amount.amount().signum() == 0) {
            throw new IllegalArgumentException("reservation must be positive");
        }

        // Idempotency per order: a retried PlaceOrder must not reserve twice.
        int newReservation = jdbc.update("""
                INSERT INTO cash_reservations (order_id, account_id, amount, currency, created_at)
                VALUES (?, ?, ?, ?, now())
                ON CONFLICT (order_id) DO NOTHING
                """, orderId, accountId, amount.amount(), amount.currency().getCurrencyCode());
        if (newReservation == 0) {
            return; // already reserved by an earlier attempt of the same order
        }

        // Check-and-act in one atomic statement.
        int updated = jdbc.update("""
                UPDATE cash_balances
                   SET available = available - ?,
                       reserved  = reserved  + ?,
                       version   = version + 1
                 WHERE account_id = ?
                   AND currency   = ?
                   AND available >= ?
                """,
                amount.amount(), amount.amount(), accountId,
                amount.currency().getCurrencyCode(), amount.amount());

        if (updated == 0) {
            // Throwing rolls back the cash_reservations insert too (same transaction).
            throw new InsufficientFundsException(accountId, amount);
        }
    }

    public static class InsufficientFundsException extends RuntimeException {
        public InsufficientFundsException(UUID accountId, Money requested) {
            // accountId is an internal UUID, not a customer-facing account number
            super("Insufficient available cash for account " + accountId + ", requested " + requested);
        }
    }
}
