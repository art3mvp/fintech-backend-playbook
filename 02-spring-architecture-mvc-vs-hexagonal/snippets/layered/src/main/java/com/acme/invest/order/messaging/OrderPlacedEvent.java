package com.acme.invest.order.messaging;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** In-process Spring application event, also reused as the Kafka payload (simple, but couples
 *  the wire contract to an internal class). */
public record OrderPlacedEvent(UUID orderId, String accountId, String isin, String side, String orderType,
                               BigDecimal quantity, BigDecimal limitPrice, String currency, Instant occurredAt) {
}
