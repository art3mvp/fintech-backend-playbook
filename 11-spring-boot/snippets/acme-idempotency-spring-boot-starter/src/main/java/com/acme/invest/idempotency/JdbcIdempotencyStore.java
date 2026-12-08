package com.acme.invest.idempotency;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * PostgreSQL implementation (INSERT ... ON CONFLICT). Each statement auto-commits because the aspect
 * runs OUTSIDE the business transaction: the IN_PROGRESS row must be visible to a concurrent duplicate
 * before the business logic starts, otherwise both requests would pass.
 *
 * Expected table (see order-service V1__orders.sql):
 *   scoped_key CHAR(64) PK, fingerprint CHAR(64), status VARCHAR(12), response_json TEXT,
 *   created_at TIMESTAMPTZ, expires_at TIMESTAMPTZ
 */
public class JdbcIdempotencyStore implements IdempotencyStore {

    private final JdbcClient jdbc;
    private final String table;
    private final Clock clock;

    public JdbcIdempotencyStore(JdbcClient jdbc, String table, Clock clock) {
        this.jdbc = jdbc;
        this.table = table;   // validated identifier (IdempotencyProperties), safe to concatenate
        this.clock = clock;
    }

    @Override
    public AcquireResult acquire(String scopedKey, String fingerprint, Duration ttl) {
        Instant now = clock.instant();
        // Lazy expiry of this key only; a periodic cleanup job deletes the rest.
        jdbc.sql("DELETE FROM " + table + " WHERE scoped_key = :k AND expires_at < :now")
                .param("k", scopedKey)
                .param("now", Timestamp.from(now))
                .update();

        int inserted = jdbc.sql("INSERT INTO " + table
                        + " (scoped_key, fingerprint, status, created_at, expires_at)"
                        + " VALUES (:k, :fp, 'IN_PROGRESS', :now, :exp)"
                        + " ON CONFLICT (scoped_key) DO NOTHING")
                .param("k", scopedKey)
                .param("fp", fingerprint)
                .param("now", Timestamp.from(now))
                .param("exp", Timestamp.from(now.plus(ttl)))
                .update();
        if (inserted == 1) {
            return new Acquired();
        }

        record Existing(String fingerprint, String status, String responseJson) { }
        Existing existing = jdbc.sql("SELECT fingerprint, status, response_json FROM " + table + " WHERE scoped_key = :k")
                .param("k", scopedKey)
                .query(Existing.class)                 // maps columns to record components by name
                .optional()
                .orElse(null);

        if (existing == null) {
            return acquire(scopedKey, fingerprint, ttl); // released/expired between our statements: try again
        }
        if (!existing.fingerprint().equals(fingerprint)) {
            return new FingerprintMismatch();
        }
        return "COMPLETED".equals(existing.status())
                ? new AlreadyCompleted(existing.responseJson())
                : new InProgress();
    }

    @Override
    public void complete(String scopedKey, String responseJson) {
        jdbc.sql("UPDATE " + table + " SET status = 'COMPLETED', response_json = :r WHERE scoped_key = :k")
                .param("r", responseJson)
                .param("k", scopedKey)
                .update();
    }

    @Override
    public void release(String scopedKey) {
        jdbc.sql("DELETE FROM " + table + " WHERE scoped_key = :k AND status = 'IN_PROGRESS'")
                .param("k", scopedKey)
                .update();
    }
}
