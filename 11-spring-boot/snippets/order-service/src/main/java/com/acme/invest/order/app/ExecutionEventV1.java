package com.acme.invest.order.app;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Consumed from executions.v1 (produced by execution-service). */
public record ExecutionEventV1(UUID executionId, UUID orderId, BigDecimal filledQuantity,
                               BigDecimal price, String currency, Instant executedAt) {
}
