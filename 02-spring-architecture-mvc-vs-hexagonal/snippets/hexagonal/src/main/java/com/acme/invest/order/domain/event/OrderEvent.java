package com.acme.invest.order.domain.event;

import com.acme.invest.order.domain.model.OrderId;

import java.time.Instant;

/**
 * Domain events of the Order aggregate. Sealed: a switch over OrderEvent is checked for
 * exhaustiveness, so adding OrderCancelled forces every handler/mapper to be updated.
 */
public sealed interface OrderEvent permits OrderPlaced {
    OrderId orderId();
    Instant occurredAt();
}
