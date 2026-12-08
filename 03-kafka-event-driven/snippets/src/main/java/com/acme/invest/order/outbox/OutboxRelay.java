package com.acme.invest.order.outbox;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Polling outbox relay: reads unpublished rows in commit-ish order and ships them to Kafka.
 *
 * <p>Guarantees: at-least-once. A crash after the Kafka ack but before the UPDATE re-sends the
 * batch; consumers dedup on eventId. Ordering: one active relay at a time (advisory lock), rows
 * sent in {@code seq} order, idempotent producer keeps per-partition order across retries.
 *
 * <p>Alternative: Debezium reading the WAL (see connect/debezium-outbox-connector.json) gives
 * lower latency and no polling load, at the cost of running Kafka Connect.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH_SIZE = 200;
    private static final TypeReference<Map<String, String>> HEADERS_TYPE = new TypeReference<>() { };

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> rawKafkaTemplate;   // StringSerializer: payload is already JSON
    private final ObjectMapper objectMapper;

    public OutboxRelay(JdbcClient jdbc, TransactionTemplate tx,
                       KafkaTemplate<String, String> outboxKafkaTemplate, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.rawKafkaTemplate = outboxKafkaTemplate;
        this.objectMapper = objectMapper;
    }

    private record Row(long seq, String topic, String key, String payload, String headersJson) {
    }

    @Scheduled(fixedDelayString = "${acme.outbox.poll-interval-ms:200}")
    public void relay() {
        Integer sent;
        do {
            sent = tx.execute(status -> relayOneBatch());
        } while (sent != null && sent == BATCH_SIZE);   // drain backlog quickly, then go back to polling
    }

    private int relayOneBatch() {
        // Transaction-scoped advisory lock: released automatically at commit/rollback.
        Boolean leader = jdbc.sql("SELECT pg_try_advisory_xact_lock(hashtext('order-service-outbox-relay'))")
                .query(Boolean.class).single();
        if (!Boolean.TRUE.equals(leader)) {
            return 0;                                   // another instance is relaying
        }

        List<Row> rows = jdbc.sql("""
                        SELECT seq, topic, message_key, payload::text, headers::text
                          FROM outbox_event
                         WHERE published_at IS NULL
                         ORDER BY seq
                         LIMIT :limit
                           FOR UPDATE SKIP LOCKED
                        """)
                .param("limit", BATCH_SIZE)
                .query((rs, n) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)))
                .list();
        if (rows.isEmpty()) {
            return 0;
        }

        // Send the whole batch asynchronously (the producer batches and pipelines it), then wait.
        List<CompletableFuture<?>> futures = rows.stream()
                .<CompletableFuture<?>>map(row -> rawKafkaTemplate.send(toRecord(row)))
                .toList();

        // A plain loop here: we need to stop at the FIRST failure to avoid marking rows after a gap,
        // which would let a later event for the same key overtake an earlier, unsent one.
        List<Long> published = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            try {
                futures.get(i).get(30, TimeUnit.SECONDS);
                published.add(rows.get(i).seq());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException | TimeoutException e) {
                log.warn("Outbox publish failed at seq={}, will retry next run", rows.get(i).seq(), e);
                break;
            }
        }

        if (!published.isEmpty()) {
            jdbc.sql("UPDATE outbox_event SET published_at = now(), attempts = attempts + 1 WHERE seq IN (:seqs)")
                    .param("seqs", published)
                    .update();
        }
        return published.size() == rows.size() ? rows.size() : 0;
    }

    private ProducerRecord<String, String> toRecord(Row row) {
        var headers = new RecordHeaders();
        readHeaders(row.headersJson()).forEach((k, v) -> headers.add(k, v.getBytes(StandardCharsets.UTF_8)));
        return new ProducerRecord<>(row.topic(), null, row.key(), row.payload(), headers);
    }

    private Map<String, String> readHeaders(String json) {
        try {
            return objectMapper.readValue(json, HEADERS_TYPE);
        } catch (Exception e) {
            throw new IllegalStateException("Corrupt outbox headers", e);
        }
    }
}
