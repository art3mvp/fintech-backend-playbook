package com.acme.invest.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Publishes outbox rows to Kafka. Runs in every replica of the service; replicas do not
 * coordinate with each other: FOR UPDATE SKIP LOCKED hands each one a disjoint batch.
 *
 *   SELECT ... FOR UPDATE           -> a second poller would WAIT on the same rows (no parallelism)
 *   SELECT ... FOR UPDATE NOWAIT    -> a second poller would ERROR
 *   SELECT ... FOR UPDATE SKIP LOCKED -> a second poller silently takes the NEXT unlocked rows
 *
 * Delivery guarantee: at-least-once. If we crash after Kafka acked but before COMMIT, the rows
 * are still unpublished and will be sent again -> consumers must be idempotent (dedupe on the
 * event id / natural key). Exactly-once end to end is not achievable here; do not promise it.
 *
 * Ordering: Kafka orders per partition (per key). Two pollers can each hold rows for the SAME
 * aggregate, and the batch that commits second may contain older events. If per-aggregate order
 * matters across batches, either run one active poller (leader election / a single-replica
 * deployment), or shard pollers by hash(aggregate_id), or use log-based CDC (Debezium), which
 * reads the WAL in commit order.
 *
 * Trade-off accepted below: the row locks (and a pooled connection) are held while waiting for
 * Kafka acks. Keep batches small and the send timeout short. The alternative "claim then send"
 * (UPDATE ... SET claimed_until = now() + '30s' ... RETURNING, commit, send, then mark published)
 * frees the DB during network I/O at the cost of a lease column and more statements.
 */
@Component
@ConditionalOnProperty(name = "acme.outbox.poller.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxPoller {

    private static final Logger log = LoggerFactory.getLogger(OutboxPoller.class);
    private static final int BATCH_SIZE = 100;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;

    public OutboxPoller(JdbcClient jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.kafka = kafka;
    }

    record OutboxRow(long id, String aggregateId, String eventType, String topic, String payload) {
    }

    @Scheduled(fixedDelayString = "${acme.outbox.poller.delay-ms:200}")
    public void pollAndPublish() {
        // Drain in a loop while full batches come back, so a burst is cleared quickly.
        Integer published;
        do {
            published = tx.execute(status -> publishOneBatch());
        } while (published != null && published == BATCH_SIZE);
    }

    private int publishOneBatch() {
        // Must run against the WRITER (it locks and updates) - TransactionTemplate is read-write.
        List<OutboxRow> rows = jdbc.sql("""
                        SELECT id, aggregate_id, event_type, topic, payload::text AS payload
                        FROM outbox
                        WHERE published_at IS NULL
                        ORDER BY id
                        LIMIT :batch
                        FOR UPDATE SKIP LOCKED
                        """)
                .param("batch", BATCH_SIZE)
                .query(OutboxRow.class)          // maps columns to record components by name
                .list();
        if (rows.isEmpty()) {
            return 0;
        }

        // Send the whole batch asynchronously, then wait once: N sends in flight, not N round trips.
        List<CompletableFuture<SendResult<String, String>>> futures = rows.stream()
                .map(row -> kafka.send(row.topic(), row.aggregateId(), row.payload()))
                .toList();
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            // Throwing rolls back: nothing is marked published; the batch is retried next tick.
            // Some records may already be in Kafka -> duplicates, which consumers tolerate.
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("Outbox batch of {} failed, will retry", rows.size(), e);
            throw new IllegalStateException("Kafka publish failed", e);
        }

        jdbc.sql("UPDATE outbox SET published_at = now(), attempts = attempts + 1 WHERE id IN (:ids)")
                .param("ids", rows.stream().map(OutboxRow::id).toList())   // expands to (?, ?, ...)
                .update();
        return rows.size();
    }

    /**
     * Housekeeping: published rows are deleted in small batches (a single huge DELETE creates
     * a long transaction, bloat and replica lag). For very high volume, partition outbox by
     * day and DROP old partitions instead - dropping a partition is instant and bloat-free.
     */
    @Scheduled(cron = "${acme.outbox.cleanup.cron:0 */10 * * * *}")
    public void deletePublished() {
        int deleted;
        do {
            deleted = jdbc.sql("""
                            DELETE FROM outbox
                            WHERE id IN (SELECT id FROM outbox
                                         WHERE published_at < now() - interval '3 days'
                                         LIMIT 5000)
                            """)
                    .update();
        } while (deleted == 5000);
    }
}
