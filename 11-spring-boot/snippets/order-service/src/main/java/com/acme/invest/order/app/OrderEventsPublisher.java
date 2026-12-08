package com.acme.invest.order.app;

import com.acme.invest.order.domain.OrderPlacedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Publishes to Kafka only AFTER the DB commit, so consumers never see an order that was rolled back.
 *
 * Remaining gap (and why production uses the transactional outbox, see ../03-kafka-event-driven/):
 * if the process dies between commit and send, or the send fails, the event is lost. AFTER_COMMIT
 * gives "no phantom events", not "no lost events".
 *
 * Rules worth knowing:
 * - If publishEvent() is called with NO active transaction, this listener is silently skipped
 *   (unless fallbackExecution = true). That is exactly what the self-invocation bug triggers.
 * - Since Spring 6.1, a @TransactionalEventListener method that is itself @Transactional must use
 *   REQUIRES_NEW or NOT_SUPPORTED (enforced at startup): in AFTER_COMMIT the original tx is
 *   finished and can no longer be joined.
 */
@Component
public class OrderEventsPublisher {

    static final String TOPIC = "orders.v1";
    private static final Logger log = LoggerFactory.getLogger(OrderEventsPublisher.class);

    private final KafkaTemplate<String, OrderEventV1> kafka;

    public OrderEventsPublisher(KafkaTemplate<String, OrderEventV1> kafka) {
        this.kafka = kafka;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT) // AFTER_COMMIT is also the default
    public void onOrderPlaced(OrderPlacedEvent event) {
        // Key = orderId: all events of one order land on one partition, so their order is preserved.
        kafka.send(TOPIC, event.orderId().toString(), OrderEventV1.placed(event))
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        // Cannot roll back the DB any more; alert + reconcile (or use the outbox).
                        log.error("Failed to publish ORDER_PLACED for order {}", event.orderId(), ex);
                    }
                });
    }
}
