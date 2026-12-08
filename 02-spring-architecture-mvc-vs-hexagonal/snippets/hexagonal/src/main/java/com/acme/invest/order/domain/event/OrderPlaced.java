package com.acme.invest.order.domain.event;

import com.acme.invest.order.domain.model.AccountId;
import com.acme.invest.order.domain.model.Isin;
import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.OrderId;
import com.acme.invest.order.domain.model.OrderType;
import com.acme.invest.order.domain.model.Quantity;
import com.acme.invest.order.domain.model.Side;

import java.time.Instant;

/**
 * Domain event: a fact, past tense, immutable. This is NOT the Kafka message: the messaging
 * adapter maps it to a versioned wire contract (OrderPlacedMessageV1), so renaming a domain
 * field never silently breaks consumers.
 */
public record OrderPlaced(
        OrderId orderId,
        AccountId accountId,
        Isin isin,
        Side side,
        OrderType type,
        Quantity quantity,
        Money limitPrice,   // null for MARKET
        Instant occurredAt) implements OrderEvent {
}
