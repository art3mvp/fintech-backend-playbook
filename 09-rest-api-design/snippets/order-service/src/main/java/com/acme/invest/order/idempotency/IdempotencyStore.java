package com.acme.invest.order.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * PostgreSQL-backed store for idempotency records.
 * <p>
 * Every statement here runs in its OWN auto-committed transaction on purpose: the IN_PROGRESS row must be
 * visible to a concurrent duplicate immediately, not when the business transaction commits.
 * All time arithmetic uses the database clock (now()) so that instances with skewed clocks agree.
 */
public class IdempotencyStore {

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public IdempotencyStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record Key(String principal, String idempotencyKey) {
    }

    public record RequestFingerprint(String method, String path, String sha256Hex) {
    }

    public record StoredResponse(int status, Map<String, String> headers, byte[] body) {
    }

    /** Outcome of trying to claim a key. Sealed so the filter's switch must handle every case. */
    public sealed interface AcquireResult {
        /** First time we see this key (or a crashed attempt was taken over): execute the request. */
        record Acquired() implements AcquireResult { }

        /** Same key, same request, already finished: send the stored response again. */
        record Replay(StoredResponse response) implements AcquireResult { }

        /** Same key, same request, another attempt is executing right now: 409, client retries later. */
        record InProgress() implements AcquireResult { }

        /** Same key, DIFFERENT request: a client bug. 422, never execute. */
        record Mismatch() implements AcquireResult { }
    }

    public AcquireResult tryAcquire(Key key, RequestFingerprint fp, Duration lease, Duration retention) {
        // At most 2 rounds: the second one only happens if the row vanished (expired + purged, or released)
        // between our INSERT and SELECT.
        for (int attempt = 0; attempt < 2; attempt++) {
            int inserted = jdbc.sql("""
                            INSERT INTO idempotency_keys
                                (principal, idem_key, http_method, request_path, request_hash,
                                 status, locked_until, expires_at)
                            VALUES (:principal, :key, :method, :path, :hash,
                                    'IN_PROGRESS', now() + make_interval(secs => :lease), now() + make_interval(secs => :retention))
                            ON CONFLICT (principal, idem_key) DO NOTHING
                            """)
                    .param("principal", key.principal())
                    .param("key", key.idempotencyKey())
                    .param("method", fp.method())
                    .param("path", fp.path())
                    .param("hash", fp.sha256Hex())
                    .param("lease", lease.toSeconds())
                    .param("retention", retention.toSeconds())
                    .update();
            if (inserted == 1) {
                return new AcquireResult.Acquired();
            }

            var existing = jdbc.sql("""
                            SELECT http_method, request_path, request_hash, status,
                                   response_status, response_headers::text AS response_headers, response_body,
                                   (expires_at   < now())                           AS expired,
                                   (locked_until < now())                           AS lease_expired
                              FROM idempotency_keys
                             WHERE principal = :principal AND idem_key = :key
                            """)
                    .param("principal", key.principal())
                    .param("key", key.idempotencyKey())
                    .query((rs, n) -> new ExistingRow(
                            rs.getString("http_method"), rs.getString("request_path"), rs.getString("request_hash"),
                            rs.getString("status"), rs.getInt("response_status"), rs.getString("response_headers"),
                            rs.getBytes("response_body"), rs.getBoolean("expired"), rs.getBoolean("lease_expired")))
                    .optional();

            if (existing.isEmpty()) {
                continue;   // vanished between INSERT and SELECT: try to insert again
            }
            var row = existing.get();

            if (row.expired()) {
                // Past retention but not purged yet: behave as if it did not exist.
                jdbc.sql("DELETE FROM idempotency_keys WHERE principal = :principal AND idem_key = :key AND expires_at < now()")
                        .param("principal", key.principal())
                        .param("key", key.idempotencyKey())
                        .update();
                continue;
            }

            // Compare the fingerprint BEFORE looking at the status: a different payload is a misuse
            // whether the original is still running or finished.
            if (!row.method().equals(fp.method()) || !row.path().equals(fp.path()) || !row.hash().equals(fp.sha256Hex())) {
                return new AcquireResult.Mismatch();
            }

            if ("COMPLETED".equals(row.status())) {
                return new AcquireResult.Replay(new StoredResponse(row.responseStatus(), readHeaders(row.headersJson()), row.body()));
            }

            // IN_PROGRESS. If the lease expired, the instance that owned it most likely crashed: take over.
            // The conditional UPDATE guarantees only ONE of several concurrent retries wins the takeover.
            if (row.leaseExpired()) {
                int taken = jdbc.sql("""
                                UPDATE idempotency_keys
                                   SET locked_until = now() + make_interval(secs => :lease)
                                 WHERE principal = :principal AND idem_key = :key
                                   AND status = 'IN_PROGRESS' AND locked_until < now()
                                """)
                        .param("lease", lease.toSeconds())
                        .param("principal", key.principal())
                        .param("key", key.idempotencyKey())
                        .update();
                if (taken == 1) {
                    // Caveat: the crashed attempt may have committed its business transaction before dying.
                    // The unique index orders(account_id, idempotency_key) makes the re-execution safe.
                    return new AcquireResult.Acquired();
                }
            }
            return new AcquireResult.InProgress();
        }
        // Extremely unlikely: the row kept disappearing. Ask the client to retry rather than guess.
        return new AcquireResult.InProgress();
    }

    public void complete(Key key, StoredResponse response) {
        jdbc.sql("""
                        UPDATE idempotency_keys
                           SET status = 'COMPLETED', locked_until = NULL,
                               response_status = :status,
                               response_headers = CAST(:headers AS jsonb),
                               response_body = :body
                         WHERE principal = :principal AND idem_key = :key AND status = 'IN_PROGRESS'
                        """)
                .param("status", response.status())
                .param("headers", writeHeaders(response.headers()))
                .param("body", response.body())
                .param("principal", key.principal())
                .param("key", key.idempotencyKey())
                .update();
    }

    /** Forget an attempt whose outcome must NOT be replayed (5xx, 429, transient 409...): the client may retry. */
    public void release(Key key) {
        jdbc.sql("DELETE FROM idempotency_keys WHERE principal = :principal AND idem_key = :key AND status = 'IN_PROGRESS'")
                .param("principal", key.principal())
                .param("key", key.idempotencyKey())
                .update();
    }

    private record ExistingRow(String method, String path, String hash, String status, int responseStatus,
                               String headersJson, byte[] body, boolean expired, boolean leaseExpired) {
    }

    private String writeHeaders(Map<String, String> headers) {
        try {
            return json.writeValueAsString(headers);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, String> readHeaders(String headersJson) {
        if (headersJson == null) {
            return Map.of();
        }
        try {
            return Objects.requireNonNullElse(json.readValue(headersJson, new TypeReference<Map<String, String>>() { }), Map.of());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
