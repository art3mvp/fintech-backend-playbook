package com.acme.invest.order;

import org.springframework.modulith.events.Externalized;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Public API of the order module (top-level package = exposed). @Externalized additionally
 * publishes it to Kafka (needs spring-modulith-events-kafka): "topic::key" with SpEL for the key.
 */
@Externalized("orders.v1::#{#this.accountId()}")
public record OrderPlaced(UUID orderId, String accountId, String isin, String side,
                          BigDecimal quantity, Instant occurredAt) {
}
