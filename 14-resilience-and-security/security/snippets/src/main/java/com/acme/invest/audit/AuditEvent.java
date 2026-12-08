package com.acme.invest.audit;

import java.time.Instant;
import java.util.UUID;

/**
 * One audit record. Deliberately contains identifiers, not payloads: no names, no tax ids, no full request
 * bodies. If you need to prove what was submitted, store a hash of the canonical request (requestDigest) and
 * keep the request itself in the business store, where retention and erasure rules already apply.
 */
public record AuditEvent(
        UUID eventId,
        Instant occurredAt,
        String actorType,        // CUSTOMER | EMPLOYEE | SERVICE
        String actorId,          // token subject: customerId, employee id, or workload identity
        String clientId,         // OAuth client (azp): which app acted on the user's behalf
        String action,           // ORDER_PLACE
        String targetId,         // accountId / orderId
        Outcome outcome,
        String reason,           // exception class or denial reason; never the exception message with user data
        String traceId,          // correlates with logs and traces
        String sourceIp,
        String requestDigest     // optional SHA-256 of the canonical request
) {
    public enum Outcome { SUCCESS, FAILURE, DENIED }
}
