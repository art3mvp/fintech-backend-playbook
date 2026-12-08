package com.acme.invest.portfolio.execution;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Corrected version of AI examples #2 and #5 (see verification.md).
 *
 * Kafka gives at-least-once delivery: after a rebalance or a crash between "DB commit" and
 * "offset commit" the same record is delivered again. The consumer must therefore be idempotent.
 * We record the executionId in processed_events in the SAME database transaction as the position
 * update (inbox / idempotent-consumer pattern), so either both happen or neither does.
 *
 * Exceptions are NOT caught here: they propagate to the container's DefaultErrorHandler
 * (see KafkaErrorHandlingConfig), which retries and then dead-letters. Swallowing them would let
 * the offset be committed and the fill would be silently lost.
 */
@Component
public class ExecutionEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(ExecutionEventConsumer.class);

    private final JdbcTemplate jdbc;
    private final PositionRepository positions;

    public ExecutionEventConsumer(JdbcTemplate jdbc, PositionRepository positions) {
        this.jdbc = jdbc;
        this.positions = positions;
    }

    @KafkaListener(topics = "executions.v1", groupId = "portfolio-service")
    @Transactional // DB transaction; the offset is committed by the container only after this returns
    public void onExecution(ConsumerRecord<String, ExecutionEvent> record) {
        ExecutionEvent event = record.value();

        // Primary key on event_id + ON CONFLICT DO NOTHING (PostgreSQL / Aurora PostgreSQL):
        // atomic "insert if absent". Returns 0 rows when the event was already processed,
        // including when a concurrent consumer (after a rebalance) inserted it first.
        int inserted = jdbc.update("""
                INSERT INTO processed_events (consumer, event_id, processed_at)
                VALUES ('portfolio-execution', ?, now())
                ON CONFLICT (consumer, event_id) DO NOTHING
                """, event.executionId());

        if (inserted == 0) {
            log.info("Duplicate execution ignored executionId={} partition={} offset={}",
                    event.executionId(), record.partition(), record.offset());
            return;
        }

        positions.applyFill(event.accountId(), event.isin(), event.signedQuantity());
        // No customer names or account numbers in logs: internal UUIDs only
        log.debug("Applied executionId={} orderId={}", event.executionId(), event.orderId());
    }
}
