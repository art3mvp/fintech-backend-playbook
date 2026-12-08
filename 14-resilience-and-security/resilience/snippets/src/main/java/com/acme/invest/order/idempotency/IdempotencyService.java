package com.acme.invest.order.idempotency;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Makes POST /v1/accounts/{accountId}/orders idempotent.
 *
 * Design: the dedup row and the business write (order + outbox row) commit in the SAME local transaction.
 * Either both exist or neither does, so there is no "key recorded but order lost" window and no separate
 * IN_PROGRESS state to clean up after a crash.
 *
 * Concurrency: two requests with the same key race on INSERT ... ON CONFLICT DO NOTHING. PostgreSQL makes the
 * second insert wait on the first transaction's uncommitted index entry. If the first commits, the second
 * sees a conflict (0 rows) and replays the stored response. If the first rolls back, the second inserts and
 * proceeds. No application lock, no race. This relies on READ COMMITTED (the PostgreSQL default): under
 * REPEATABLE READ the waiting insert fails with a serialization error instead, which you would then retry.
 *
 * Why ON CONFLICT instead of catching DuplicateKeyException: in PostgreSQL a failed statement aborts the
 * whole transaction, so you could not even read the existing row afterwards without a savepoint.
 *
 * Precondition: the action must only do local DB work (persist order + outbox). Routing to the market
 * happens asynchronously after commit. Never hold this transaction open across a network call.
 */
@Service
public class IdempotencyService {

    private static final Duration KEY_TTL = Duration.ofHours(24); // must exceed the longest client retry window

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public IdempotencyService(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public StoredResponse execute(UUID accountId, String key, String canonicalRequestJson,
                                  Supplier<StoredResponse> action) {
        String requestHash = sha256Hex(canonicalRequestJson);
        var params = new MapSqlParameterSource()
                .addValue("accountId", accountId)
                .addValue("key", key)
                .addValue("hash", requestHash)
                .addValue("expiresAt", java.sql.Timestamp.from(clock.instant().plus(KEY_TTL)));

        int inserted = jdbc.update("""
                INSERT INTO idempotency_keys (account_id, idempotency_key, request_hash, expires_at)
                VALUES (:accountId, :key, :hash, :expiresAt)
                ON CONFLICT (account_id, idempotency_key) DO NOTHING
                """, params);

        if (inserted == 0) {
            return replay(params, requestHash);
        }

        StoredResponse response = action.get(); // persists Order + outbox row in this same transaction
        jdbc.update("""
                UPDATE idempotency_keys
                   SET response_status = :status, response_body = CAST(:body AS JSONB), order_id = :orderId
                 WHERE account_id = :accountId AND idempotency_key = :key
                """, params
                .addValue("status", response.httpStatus())
                .addValue("body", response.bodyJson())
                .addValue("orderId", response.orderId()));
        return response;
    }

    private StoredResponse replay(MapSqlParameterSource params, String requestHash) {
        return jdbc.queryForObject("""
                SELECT request_hash, response_status, response_body::text AS body, order_id
                  FROM idempotency_keys
                 WHERE account_id = :accountId AND idempotency_key = :key
                """, params, (rs, i) -> {
            if (!rs.getString("request_hash").equals(requestHash)) {
                // Same key, different payload: a client bug. Do NOT silently return the old order.
                throw new IdempotencyKeyReuseException();                      // map to 422
            }
            int status = rs.getInt("response_status");
            if (rs.wasNull()) {
                // Only reachable with weaker isolation or a manual insert; tell the client to retry later.
                throw new RequestInProgressException();                        // map to 409 + Retry-After
            }
            return new StoredResponse(status, rs.getString("body"), rs.getObject("order_id", UUID.class), true);
        });
    }

    static String sha256Hex(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory in every JDK", e);
        }
    }

    /** What we replay to a retrying client: same status, same body, flagged so we can add a header. */
    public record StoredResponse(int httpStatus, String bodyJson, UUID orderId, boolean replayed) { }

    public static final class IdempotencyKeyReuseException extends RuntimeException { }
    public static final class RequestInProgressException extends RuntimeException { }
}
