package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A fill/trade as consumed from executions.v1 (at-least-once delivery, so it can arrive twice).
 * tradeId and executedAt come from the venue, which makes the DynamoDB key of the trade
 * deterministic: a redelivered fill maps to exactly the same item key.
 */
public record Fill(
        String tradeId,
        String orderId,
        String accountId,
        String isin,
        Side side,
        BigDecimal quantity,
        Money price,
        Instant executedAt) {

    public Money grossAmount() {
        return price.multiply(quantity);
    }
}
