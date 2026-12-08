package com.acme.invest.portfolio.lambda;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;

/**
 * The "detail" of a FillExecuted event published by execution-service on the EventBridge bus.
 * fillId is unique per execution and is the business idempotency key: the same fill can reach us
 * twice through different SQS messages (EventBridge and SQS are both at-least-once), so the SQS
 * messageId is NOT a safe dedup key.
 */
public record FillExecuted(
        String fillId,
        String orderId,
        String accountId,
        String isin,
        Side side,
        BigDecimal quantity,
        Money price,
        Instant executedAt) {

    public enum Side { BUY, SELL }

    public record Money(BigDecimal amount, Currency currency) {
        public Money {
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(currency, "currency");
        }
    }

    public FillExecuted {
        Objects.requireNonNull(fillId, "fillId");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(isin, "isin");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(price, "price");
        if (quantity == null || quantity.signum() <= 0) {
            throw new IllegalArgumentException("quantity must be > 0 for fill " + fillId);
        }
    }

    /** Signed change to the position: buys add, sells subtract. */
    public BigDecimal signedQuantity() {
        return side == Side.BUY ? quantity : quantity.negate();
    }
}
