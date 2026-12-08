package com.acme.invest.portfolio.cash;

import com.acme.invest.shared.Money;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * portfolio-service: earmarks cash for a BUY order before it is routed to the market.
 *
 * THE RACE THIS PREVENTS
 * ----------------------
 * Account has 1,000 EUR available. Two BUY orders of 800 EUR arrive at the same moment
 * (double-click, two devices, a retry). The naive "read, check in Java, write" version:
 *
 *   T1: SELECT available -> 1000          T2: SELECT available -> 1000
 *   T1: 1000 >= 800, ok                   T2: 1000 >= 800, ok
 *   T1: UPDATE SET available = 200        T2: UPDATE SET available = 200   (lost update!)
 *
 * Both orders are accepted, 1,600 EUR is committed against 1,000 EUR: an overdraft the broker
 * must fund. Under READ COMMITTED (the PostgreSQL default) nothing stops this, because each
 * transaction decided on a value that was already stale when it wrote.
 *
 * THE FIX: one conditional UPDATE that checks and modifies atomically:
 *
 *   UPDATE cash_balances SET available = available - :amt, reserved = reserved + :amt
 *   WHERE account_id = :acc AND currency = :ccy AND available >= :amt
 *
 * T2's UPDATE blocks on T1's row lock. When T1 commits, PostgreSQL re-evaluates T2's WHERE
 * clause against the NEW row version (200 >= 800 is false), so T2 updates 0 rows and we reject
 * the order. No explicit lock, no retry loop, one round trip. The CHECK (available >= 0)
 * constraint is the safety net if someone ever writes the naive version anyway.
 * (Under REPEATABLE READ/SERIALIZABLE, T2 would instead fail with a serialization error
 * (SQLSTATE 40001) and would need to be retried.)
 *
 * The same transaction also writes the double-entry ledger journal and an outbox event, so
 * "balance changed", "ledger booked" and "event will be published" are all-or-nothing.
 */
@Service
public class CashReservationService {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public CashReservationService(JdbcClient jdbc, ObjectMapper objectMapper, Clock clock) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public enum ReservationResult { RESERVED, ALREADY_RESERVED }

    // RuntimeException -> rollback by default. Checked exceptions do NOT roll back unless
    // listed in rollbackFor: a classic source of half-committed money movements.
    @Transactional
    public ReservationResult reserveForOrder(UUID accountId, UUID orderId, Money amount) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("Reservation amount must be positive");
        }
        var currency = amount.currency().getCurrencyCode();
        var journalId = UUID.randomUUID();

        // Never wait forever behind a stuck transaction: fail this request instead of piling
        // up connections. SET LOCAL lasts until the end of this transaction only.
        jdbc.sql("SET LOCAL lock_timeout = '2s'").update();

        // 1. Idempotency: one RESERVE journal per order (UNIQUE constraint). A retry of the same
        //    order gets 0 rows and returns early without touching the balance. If a concurrent
        //    duplicate is in flight, this INSERT waits for it and then sees the conflict.
        int journalRows = jdbc.sql("""
                        INSERT INTO journal_entries (journal_id, journal_type, reference_type, reference_id, description)
                        VALUES (:journalId, 'RESERVE', 'ORDER', :orderId, 'Cash reserved for BUY order')
                        ON CONFLICT (journal_type, reference_type, reference_id) DO NOTHING
                        """)
                .param("journalId", journalId)
                .param("orderId", orderId)
                .update();
        if (journalRows == 0) {
            return ReservationResult.ALREADY_RESERVED;
        }

        // 2. Atomic check-and-reserve (see class comment). Row lock held until commit.
        int balanceRows = jdbc.sql("""
                        UPDATE cash_balances
                        SET available  = available - :amount,
                            reserved   = reserved  + :amount,
                            version    = version + 1,
                            updated_at = now()
                        WHERE account_id = :accountId
                          AND currency   = :currency
                          AND available >= :amount
                        """)
                .param("amount", amount.amount())
                .param("accountId", accountId)
                .param("currency", currency)
                .update();
        if (balanceRows == 0) {
            // Unchecked -> the journal row inserted above is rolled back with everything else.
            throw new InsufficientFundsException(accountId, amount);
        }

        // 3. Double-entry: debit AVAILABLE (+), credit RESERVED (-). Sum per journal = 0, which
        //    the deferred constraint trigger verifies at COMMIT.
        int legs = jdbc.sql("""
                        INSERT INTO postings (journal_id, ledger_account_id, currency, amount)
                        SELECT :journalId, la.ledger_account_id, :currency,
                               CASE la.kind WHEN 'CUSTOMER_CASH_AVAILABLE'
                                            THEN CAST(:amount AS NUMERIC)
                                            ELSE -CAST(:amount AS NUMERIC) END
                        FROM ledger_accounts la
                        WHERE la.account_id = :accountId
                          AND la.currency   = :currency
                          AND la.kind IN ('CUSTOMER_CASH_AVAILABLE', 'CUSTOMER_CASH_RESERVED')
                        """)
                .param("journalId", journalId)
                .param("currency", currency)
                .param("amount", amount.amount())
                .param("accountId", accountId)
                .update();
        if (legs != 2) {
            throw new IllegalStateException("Ledger accounts missing for account " + accountId);
        }

        // 4. Outbox row in the SAME transaction: the event exists if and only if the money moved.
        var event = new CashReserved(accountId, orderId, amount.amount(), currency, Instant.now(clock));
        jdbc.sql("""
                        INSERT INTO outbox (aggregate_type, aggregate_id, event_type, topic, payload)
                        VALUES ('Account', :aggregateId, 'CashReserved', 'positions.v1', CAST(:payload AS JSONB))
                        """)
                .param("aggregateId", accountId.toString())   // Kafka key: per-account ordering
                .param("payload", toJson(event))
                .update();

        return ReservationResult.RESERVED;
    }

    /**
     * Pessimistic alternative: lock the row first, decide in Java, then write.
     * Correct too (T2 blocks on FOR UPDATE until T1 commits, then reads the fresh value), and
     * the right tool when the decision needs more than a WHERE clause can express (several
     * rules, calls to a limits engine with data already loaded, etc.). Costs: two round trips
     * and the lock is held while Java runs - keep that code short and never call a remote
     * service while holding it.
     */
    @Transactional
    public void reserveWithPessimisticLock(UUID accountId, Money amount) {
        var currency = amount.currency().getCurrencyCode();
        var available = jdbc.sql("""
                        SELECT available FROM cash_balances
                        WHERE account_id = :accountId AND currency = :currency
                        FOR UPDATE
                        """)
                .param("accountId", accountId)
                .param("currency", currency)
                .query(BigDecimal.class)
                .optional()
                .orElseThrow(() -> new InsufficientFundsException(accountId, amount));

        if (available.compareTo(amount.amount()) < 0) {
            throw new InsufficientFundsException(accountId, amount);
        }
        jdbc.sql("""
                        UPDATE cash_balances
                        SET available = available - :amount, reserved = reserved + :amount,
                            version = version + 1, updated_at = now()
                        WHERE account_id = :accountId AND currency = :currency
                        """)
                .param("amount", amount.amount())
                .param("accountId", accountId)
                .param("currency", currency)
                .update();
        // (ledger + outbox as in reserveForOrder, omitted)
    }

    private String toJson(Object event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise event", e);
        }
    }

    /** Event payload published to positions.v1 (portfolio-service owns cash and positions). */
    public record CashReserved(UUID accountId, UUID orderId, BigDecimal amount, String currency, Instant occurredAt) {
    }
}
