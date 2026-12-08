package com.acme.invest.idempotency;

import java.time.Duration;

/**
 * SPI: the auto-configuration provides a JDBC implementation, but an application can declare its own
 * bean (Redis, DynamoDB conditional writes...) and the default backs off (@ConditionalOnMissingBean).
 */
public interface IdempotencyStore {

    sealed interface AcquireResult permits Acquired, AlreadyCompleted, InProgress, FingerprintMismatch {
    }

    /** We own the key: run the business logic. */
    record Acquired() implements AcquireResult {
    }

    /** Finished earlier: replay this response. */
    record AlreadyCompleted(String responseJson) implements AcquireResult {
    }

    /** Another request with the same key is running right now. */
    record InProgress() implements AcquireResult {
    }

    /** Key reused with a different request body: client bug, never replay. */
    record FingerprintMismatch() implements AcquireResult {
    }

    AcquireResult acquire(String scopedKey, String fingerprint, Duration ttl);

    void complete(String scopedKey, String responseJson);

    /** Forget the key after a failed execution so the client can retry. */
    void release(String scopedKey);
}
