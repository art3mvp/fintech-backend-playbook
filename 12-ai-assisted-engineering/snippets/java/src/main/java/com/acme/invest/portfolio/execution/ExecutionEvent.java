package com.acme.invest.portfolio.execution;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Payload of executions.v1 (a fill). executionId is unique per fill and is the idempotency key. */
public record ExecutionEvent(
        UUID executionId,
        UUID orderId,
        UUID accountId,
        String isin,
        Side side,
        BigDecimal quantity,
        BigDecimal price,
        String currency,
        Instant executedAt) {

    public enum Side { BUY, SELL }

    /** Signed quantity: BUY increases the position, SELL decreases it. */
    public BigDecimal signedQuantity() {
        return side == Side.BUY ? quantity : quantity.negate();
    }
}
