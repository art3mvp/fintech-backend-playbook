package com.acme.invest.order.outbox;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Polling relay for the transactional outbox (the alternative is Debezium CDC on the WAL).
 *
 * Guarantees: at-least-once. If we crash after Kafka acked but before UPDATE commits, the row is sent again,
 * so consumers MUST dedupe on the event id (header "eventId"). That is the deal: the outbox removes the
 * dual-write problem (DB commit + Kafka send are not atomic), it does not give you exactly-once.
 *
 * FOR UPDATE SKIP LOCKED lets several pods relay in parallel without sending the same row twice concurrently.
 * Per-order ordering holds because the Kafka key is the orderId and we send in created_at order per batch.
 */
@Component
public class OutboxRelay {

    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka; // producer configured with acks=all, enable.idempotence=true

    public OutboxRelay(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka) {
        this.jdbc = jdbc;
        this.kafka = kafka;
    }

    record OutboxRow(UUID id, UUID aggregateId, String eventType, String payload) { }

    @Scheduled(fixedDelay = 200)
    @Transactional
    public void relayBatch() throws Exception {
        List<OutboxRow> rows = jdbc.query("""
                SELECT id, aggregate_id, event_type, payload::text AS payload
                  FROM outbox_events
                 WHERE published_at IS NULL
                 ORDER BY created_at
                 LIMIT 100
                 FOR UPDATE SKIP LOCKED
                """, (rs, i) -> new OutboxRow(rs.getObject("id", UUID.class), rs.getObject("aggregate_id", UUID.class),
                rs.getString("event_type"), rs.getString("payload")));

        for (OutboxRow row : rows) { // sequential on purpose: keeps per-key order and stops at the first failure
            var record = new org.apache.kafka.clients.producer.ProducerRecord<>("orders.v1",
                    row.aggregateId().toString(), row.payload());
            record.headers().add("eventId", row.id().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            record.headers().add("eventType", row.eventType().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            kafka.send(record).get(5, TimeUnit.SECONDS); // wait for the broker ack before marking as published
            jdbc.update("UPDATE outbox_events SET published_at = now() WHERE id = ?", row.id());
        }
    }
}
