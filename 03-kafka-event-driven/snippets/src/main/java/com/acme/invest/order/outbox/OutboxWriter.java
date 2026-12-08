package com.acme.invest.order.outbox;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.common.events.EventHeaders;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.HashMap;

/**
 * Appends an event to the outbox. {@code MANDATORY} propagation makes it impossible to call this
 * outside the business transaction: writing the outbox in its own transaction would re-create
 * the dual-write problem the pattern exists to solve.
 */
@Component
public class OutboxWriter {

    private final OutboxEventRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OutboxWriter(OutboxEventRepository repository, ObjectMapper objectMapper, Clock clock) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(String topic, String key, String aggregateType, String aggregateId,
                       long aggregateVersion, EventEnvelope<?> event) {
        var headers = new HashMap<String, String>();
        headers.put(EventHeaders.EVENT_ID, event.eventId().toString());
        headers.put(EventHeaders.EVENT_TYPE, event.eventType());
        headers.put(EventHeaders.SCHEMA_VERSION, Integer.toString(event.schemaVersion()));
        headers.put(EventHeaders.CORRELATION_ID, event.correlationId().toString());
        if (event.causationId() != null) {
            headers.put(EventHeaders.CAUSATION_ID, event.causationId().toString());
        }
        headers.put(EventHeaders.SOURCE, event.source());

        repository.save(new OutboxEvent(event.eventId(), aggregateType, aggregateId, aggregateVersion,
                topic, key, event.eventType(), toJson(event), headers, clock.instant()));
    }

    private String toJson(EventEnvelope<?> event) {
        try {
            // Serialise NOW, inside the transaction: the stored bytes are exactly what gets published,
            // even if the Java classes change before the relay runs (e.g. during a deployment).
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise event " + event.eventId(), e);
        }
    }
}
