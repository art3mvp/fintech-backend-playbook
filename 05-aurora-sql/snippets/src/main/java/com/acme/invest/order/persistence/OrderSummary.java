package com.acme.invest.order.persistence;

import com.acme.invest.order.domain.OrderSide;
import com.acme.invest.order.domain.OrderStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Read-only DTO projection for list screens (JPQL constructor expression). */
public record OrderSummary(UUID orderId, UUID instrumentId, OrderSide side, BigDecimal quantity,
                           BigDecimal filledQuantity, OrderStatus status, Instant createdAt) {
}
