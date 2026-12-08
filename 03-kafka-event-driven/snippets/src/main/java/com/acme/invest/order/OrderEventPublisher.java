package com.acme.invest.order;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.common.events.EventHeaders;
import com.acme.invest.order.events.OrderEvent;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

/**
 * Publishes order events with an explicit key and metadata headers.
 *
 * <p>WARNING: calling this directly after a DB commit is the "dual write" problem: if the process
 * dies between the commit and the send, the order exists but nobody hears about it. In order-service
 * state-changing code writes to the outbox and {@code OutboxRelay} ships it. A direct publisher like
 * this one is fine for events NOT tied to a local DB change (e.g. pricing-service publishing ticks).
 */
@Component
public class OrderEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderEventPublisher.class);
    private static final String TOPIC = "orders.v1";

    private final KafkaTemplate<String, Object> kafkaTemplate;

    public OrderEventPublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    public CompletableFuture<SendResult<String, Object>> publish(EventEnvelope<? extends OrderEvent> event) {
        // Key = accountId: every event for one account lands on one partition, so consumers see
        // OrderPlaced before OrderCancelled and BUY fills before the SELL that depends on them.
        String key = event.payload().accountId().toString();

        var headers = new RecordHeaders();
        headers.add(EventHeaders.EVENT_ID, bytes(event.eventId()));
        headers.add(EventHeaders.EVENT_TYPE, bytes(event.eventType()));
        headers.add(EventHeaders.SCHEMA_VERSION, bytes(Integer.toString(event.schemaVersion())));
        headers.add(EventHeaders.CORRELATION_ID, bytes(event.correlationId()));
        if (event.causationId() != null) {
            headers.add(EventHeaders.CAUSATION_ID, bytes(event.causationId()));
        }
        headers.add(EventHeaders.SOURCE, bytes(event.source()));

        // Partition = null -> let the default partitioner hash the key (murmur2).
        // Timestamp = business time, so time-based consumers/Streams windows use when it happened.
        var record = new ProducerRecord<String, Object>(TOPIC, null,
                event.occurredAt().toEpochMilli(), key, event, headers);

        return kafkaTemplate.send(record).whenComplete((result, ex) -> {
            if (ex != null) {
                // After delivery.timeout.ms the producer gives up. The caller (outbox relay) must NOT
                // mark the row as published, so it will be retried on the next relay run.
                log.error("Failed to publish {} eventId={}", event.eventType(), event.eventId(), ex);
            } else {
                var md = result.getRecordMetadata();
                log.debug("Published {} eventId={} to {}-{}@{}", event.eventType(), event.eventId(),
                        md.topic(), md.partition(), md.offset());
            }
        });
    }

    private static byte[] bytes(Object value) {
        return value.toString().getBytes(StandardCharsets.UTF_8);
    }
}
