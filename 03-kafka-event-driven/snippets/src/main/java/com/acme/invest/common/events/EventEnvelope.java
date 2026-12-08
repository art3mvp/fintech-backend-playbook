package com.acme.invest.common.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Standard envelope for every Acme Invest event.
 *
 * <p>Metadata lives in the payload (not only in Kafka headers) so it survives anything that
 * strips headers: S3 sinks, replays from a data lake, manual re-publishing from a DLT.
 * The same ids are ALSO copied to headers (see {@link EventHeaders}) so infrastructure
 * (tracing, routing, DLT tooling) can read them without deserialising the body.
 *
 * @param eventId       unique per event; the consumer-side dedup key. Generated ONCE by the producer
 *                      and reused on every retry, otherwise idempotent consumers cannot work.
 * @param eventType     logical type, e.g. "ExecutionReported"
 * @param schemaVersion version of the payload contract, e.g. 2
 * @param occurredAt    business time (when the fill happened), not the time we published it
 * @param correlationId ties together everything caused by one user intent (one order placement)
 * @param causationId   eventId (or command id) of the message that directly caused this one
 * @param source        producing service, e.g. "execution-service"
 * @param payload       the domain event
 */
public record EventEnvelope<T>(
        UUID eventId,
        String eventType,
        int schemaVersion,
        Instant occurredAt,
        UUID correlationId,
        UUID causationId,
        String source,
        T payload) {

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(payload, "payload");
    }

    /** First event of a flow: it is its own correlation root and has no cause. */
    public static <T> EventEnvelope<T> root(String eventType, int version, Instant occurredAt, String source, T payload) {
        var id = UUID.randomUUID();
        return new EventEnvelope<>(id, eventType, version, occurredAt, id, null, source, payload);
    }

    /** Event caused by another message: inherit correlation, point causation at the parent. */
    public <R> EventEnvelope<R> caused(String type, int version, Instant occurredAt, String source, R newPayload) {
        return new EventEnvelope<>(UUID.randomUUID(), type, version, occurredAt, correlationId, eventId, source, newPayload);
    }
}
