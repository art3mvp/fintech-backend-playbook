package com.acme.invest.order.patterns.template;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * TEMPLATE METHOD: the base class fixes the skeleton (dedupe -> handle -> mark processed) in a
 * final method; subclasses fill in only the variable step. Every Kafka consumer in the service
 * gets idempotency right because nobody can forget a step.
 *
 * Note: Spring's JdbcTemplate/KafkaTemplate/TransactionTemplate are named "templates" but use
 * CALLBACKS (composition), not subclassing. Today composition is usually preferred; inheritance
 * is acceptable here because the skeleton is stable and small.
 */
public abstract class AbstractIdempotentEventHandler<E> {

    private final Logger log = LoggerFactory.getLogger(getClass());
    private final ProcessedEventStore processedEvents;

    protected AbstractIdempotentEventHandler(ProcessedEventStore processedEvents) {
        this.processedEvents = processedEvents;
    }

    /** The template method. final: subclasses cannot change the algorithm's order. */
    public final void handle(String eventId, E event) {
        if (processedEvents.alreadyProcessed(eventId)) {
            log.debug("Skipping duplicate event {}", eventId); // at-least-once delivery => duplicates
            return;
        }
        doHandle(event);                         // the variable step (hook)
        processedEvents.markProcessed(eventId);  // same DB transaction as doHandle in a real impl
    }

    protected abstract void doHandle(E event);

    public interface ProcessedEventStore {
        boolean alreadyProcessed(String eventId);

        void markProcessed(String eventId);
    }
}
