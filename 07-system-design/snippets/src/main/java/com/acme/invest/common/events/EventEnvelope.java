package com.acme.invest.common.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The envelope every Acme Invest event is wrapped in, on every topic
 * (orders.v1, executions.v1, positions.v1, prices.v1).
 *
 * Why each field exists (this is what you explain on the whiteboard):
 * <ul>
 *   <li>{@code eventId}: globally unique; consumers dedup on it (inbox table / processed-ids set).</li>
 *   <li>{@code eventType} + {@code schemaVersion}: consumers route and upcast without parsing the payload first.</li>
 *   <li>{@code aggregateId}: also the Kafka message key, so all events of one order land in one
 *       partition and keep their relative order.</li>
 *   <li>{@code aggregateVersion}: monotonic per aggregate; lets a consumer detect gaps and drop
 *       stale events ("I already applied version 7, ignore version 6").</li>
 *   <li>{@code occurredAt} (business time) vs the broker timestamp (transport time): never mix them.</li>
 *   <li>{@code correlationId}: same for the whole business flow (one order placement across services);
 *       {@code causationId}: the eventId/request that directly caused this one. Together they rebuild the saga.</li>
 *   <li>{@code traceparent}: W3C trace context so the trace survives the async hop.</li>
 * </ul>
 * Kafka specifics (headers vs body, serializers, schema registry) live in ../03-kafka-event-driven/.
 */
public record EventEnvelope<T>(
        UUID eventId,
        String eventType,          // e.g. "OrderPlaced"
        int schemaVersion,         // payload schema version, bumped on breaking change
        String source,             // producing service, e.g. "order-service"
        String aggregateType,      // e.g. "Order"
        String aggregateId,        // e.g. the orderId; used as the partition key
        long aggregateVersion,     // per-aggregate sequence number
        Instant occurredAt,
        String correlationId,
        String causationId,
        String traceparent,        // nullable
        T payload) {

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(aggregateId, "aggregateId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(payload, "payload");
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion must be >= 1");
        }
    }

    /** Creates the first event of a flow: correlation starts here. */
    public static <T> EventEnvelope<T> first(String eventType, int schemaVersion, String source,
                                             String aggregateType, String aggregateId, long aggregateVersion,
                                             Instant occurredAt, String traceparent, T payload) {
        UUID id = UUID.randomUUID();
        return new EventEnvelope<>(id, eventType, schemaVersion, source, aggregateType, aggregateId,
                aggregateVersion, occurredAt, id.toString(), id.toString(), traceparent, payload);
    }

    /** Creates an event caused by {@code cause}: keeps the correlation id, points causation at the parent. */
    public <R> EventEnvelope<R> causes(String newEventType, int newSchemaVersion, String newSource,
                                       String newAggregateType, String newAggregateId, long newAggregateVersion,
                                       Instant newOccurredAt, R newPayload) {
        return new EventEnvelope<>(UUID.randomUUID(), newEventType, newSchemaVersion, newSource,
                newAggregateType, newAggregateId, newAggregateVersion, newOccurredAt,
                correlationId, eventId.toString(), traceparent, newPayload);
    }
}
