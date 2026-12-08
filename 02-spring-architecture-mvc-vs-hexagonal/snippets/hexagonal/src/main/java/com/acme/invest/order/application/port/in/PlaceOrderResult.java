package com.acme.invest.order.application.port.in;

import com.acme.invest.order.domain.model.OrderId;
import com.acme.invest.order.domain.model.OrderStatus;

import java.time.Instant;

/** Output of the use case. The aggregate itself is not returned, so adapters cannot mutate it. */
public record PlaceOrderResult(OrderId orderId, OrderStatus status, Instant createdAt) {
}
