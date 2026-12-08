package com.acme.invest.portfolio.messaging;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.execution.events.ExecutionReported;
import com.acme.invest.order.events.OrderEvent.Side;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;

/**
 * Applies fills to positions exactly once per eventId, using a dedup ("inbox") table written in
 * the same DB transaction as the position update.
 *
 * <p>Why not Kafka EOS? Kafka transactions cover Kafka writes + offset commits only. Our side
 * effect is a PostgreSQL update, which Kafka cannot enlist. The database is the only place where
 * "already processed" and "effect applied" can be made atomic.
 */
@Service
public class PositionProjector {

    static final String CONSUMER_NAME = "portfolio-service.executions";

    private final JdbcClient jdbc;

    public PositionProjector(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return true if applied, false if it was a duplicate and nothing changed. */
    @Transactional
    public boolean applyOnce(EventEnvelope<ExecutionReported> event, String topic, int partition, long offset) {
        int inserted = jdbc.sql("""
                        INSERT INTO processed_event (consumer_name, event_id, topic, kafka_partition, kafka_offset)
                        VALUES (:consumer, :eventId, :topic, :partition, :offset)
                        ON CONFLICT (consumer_name, event_id) DO NOTHING
                        """)
                .param("consumer", CONSUMER_NAME)
                .param("eventId", event.eventId())
                .param("topic", topic)
                .param("partition", partition)
                .param("offset", offset)
                .update();
        if (inserted == 0) {
            return false;   // duplicate delivery (producer retry, rebalance, replay): skip silently
        }

        ExecutionReported fill = event.payload();
        // Second safety net: the venue execution id is unique even if an upstream bug re-emitted
        // the same fill with a NEW eventId. A violation here rolls back the whole transaction.
        jdbc.sql("""
                        INSERT INTO position_ledger (execution_id, account_id, isin, signed_qty, price, currency, executed_at)
                        VALUES (:executionId, :accountId, :isin, :qty, :price, :currency, :executedAt)
                        """)
                .param("executionId", fill.executionId())
                .param("accountId", fill.accountId())
                .param("isin", fill.isin())
                .param("qty", fill.signedQuantity())
                .param("price", fill.price().amount())
                .param("currency", fill.price().currency().getCurrencyCode())
                .param("executedAt", Timestamp.from(fill.executedAt()))
                .update();

        if (fill.side() == Side.BUY) {
            jdbc.sql("""
                            INSERT INTO position (account_id, isin, quantity, cost_basis, currency)
                            VALUES (:accountId, :isin, :qty, :cost, :currency)
                            ON CONFLICT (account_id, isin) DO UPDATE
                               SET quantity   = position.quantity + EXCLUDED.quantity,
                                   cost_basis = position.cost_basis + EXCLUDED.cost_basis,
                                   updated_at = now()
                            """)
                    .param("accountId", fill.accountId())
                    .param("isin", fill.isin())
                    .param("qty", fill.quantity())
                    .param("cost", fill.grossAmount().amount())
                    .param("currency", fill.price().currency().getCurrencyCode())
                    .update();
        } else {
            // Average-cost method: selling X% of the quantity removes X% of the cost basis.
            // In PostgreSQL every SET expression sees the OLD row values, so the order is safe.
            int updated = jdbc.sql("""
                            UPDATE position
                               SET cost_basis = cost_basis - (cost_basis * :qty / quantity),
                                   quantity   = quantity - :qty,
                                   updated_at = now()
                             WHERE account_id = :accountId AND isin = :isin AND quantity >= :qty
                            """)
                    .param("accountId", fill.accountId())
                    .param("isin", fill.isin())
                    .param("qty", fill.quantity())
                    .update();
            if (updated == 0) {
                // Oversell: either an upstream bug or events processed out of order. Not retryable.
                throw new NonRetryableEventException("SELL fill " + fill.executionId()
                        + " exceeds position for account " + fill.accountId() + " / " + fill.isin());
            }
        }
        return true;
    }
}
