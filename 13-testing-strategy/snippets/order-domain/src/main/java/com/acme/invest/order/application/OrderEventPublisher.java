package com.acme.invest.order.application;

/** Port to orders.v1; the Kafka adapter implements it (ideally through a transactional outbox). */
public interface OrderEventPublisher {
    void publish(OrderEvent event);
}
