package com.acme.invest.portfolio.messaging;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.execution.events.ExecutionReported;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Idempotent consumer of {@code executions.v1}.
 *
 * <p>Flow per record: DB transaction (dedup insert + position update) commits -> acknowledge ->
 * the container commits the offset. A crash between the DB commit and the offset commit causes a
 * redelivery, which the dedup table turns into a no-op. That is "effectively once" processing on
 * top of at-least-once delivery.
 *
 * <p>Ordering: key = accountId, so all fills of an account arrive on one partition and are handled
 * by one thread in offset order. Concurrency comes from partitions, not from threads inside a listener.
 */
@Component
public class ExecutionListener {

    private static final Logger log = LoggerFactory.getLogger(ExecutionListener.class);

    private final PositionProjector projector;

    public ExecutionListener(PositionProjector projector) {
        this.projector = projector;
    }

    @KafkaListener(id = "portfolio-executions", topics = "executions.v1",
            containerFactory = "executionListenerFactory")
    public void onExecution(ConsumerRecord<String, EventEnvelope<ExecutionReported>> record, Acknowledgment ack) {
        var event = record.value();
        boolean applied = projector.applyOnce(event, record.topic(), record.partition(), record.offset());
        if (!applied) {
            log.info("Duplicate execution event {} at {}-{}@{} ignored",
                    event.eventId(), record.topic(), record.partition(), record.offset());
        }
        // Reached only if the DB transaction committed. If applyOnce throws, we do NOT ack and the
        // DefaultErrorHandler decides: retry (transient) or dead-letter (non-retryable).
        ack.acknowledge();
    }
}
