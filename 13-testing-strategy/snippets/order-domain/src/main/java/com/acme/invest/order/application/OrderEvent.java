package com.acme.invest.order.application;

import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Side;

import java.math.BigDecimal;
import java.time.Instant;

/** Events published to orders.v1. Sealed so consumers can switch exhaustively. */
public sealed interface OrderEvent {
    String orderId();
    Instant occurredAt();

    record OrderPlaced(String orderId, String accountId, String isin, Side side, BigDecimal quantity,
                       Money reservedAmount, Instant occurredAt) implements OrderEvent {}

    record OrderRejected(String orderId, String accountId, String reason, Instant occurredAt) implements OrderEvent {}
}
