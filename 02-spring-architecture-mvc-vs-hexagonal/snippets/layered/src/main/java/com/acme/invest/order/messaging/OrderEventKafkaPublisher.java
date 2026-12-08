package com.acme.invest.order.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Observer pattern, Spring style: the service publishes an application event and does not know
 * this listener exists. AFTER_COMMIT means a rolled-back order never reaches Kafka.
 * Same caveat as any after-commit send: a crash between commit and send loses the event.
 * If no transaction is active, @TransactionalEventListener ignores the event unless
 * fallbackExecution = true. A classic silent bug.
 */
@Component
public class OrderEventKafkaPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderEventKafkaPublisher.class);

    private final KafkaTemplate<String, Object> kafkaTemplate;

    public OrderEventKafkaPublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(OrderPlacedEvent event) {
        kafkaTemplate.send("orders.v1", event.accountId(), event).whenComplete((result, ex) -> {
            if (ex != null) {
                log.error("Failed to publish OrderPlaced for order {}", event.orderId(), ex);
            }
        });
    }
}
