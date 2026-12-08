package com.acme.invest.execution.events;

import com.acme.invest.common.money.Money;
import com.acme.invest.order.events.OrderEvent.Side;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A fill (full or partial) reported by execution-service on {@code executions.v1}, key = accountId.
 *
 * @param executionId venue/broker execution id; unique per fill and a natural dedup key
 * @param quantity    BigDecimal because Acme Invest supports fractional shares
 * @param price       execution price in the instrument's trading currency
 * @param fees        commissions/fees in the account's base currency (may differ from price currency)
 */
public record ExecutionReported(
        String executionId,
        UUID orderId,
        UUID accountId,
        String isin,
        Side side,
        BigDecimal quantity,
        Money price,
        Money fees,
        Instant executedAt) {

    /** Signed quantity: + for BUY, - for SELL. Handy when aggregating positions. */
    public BigDecimal signedQuantity() {
        return side == Side.BUY ? quantity : quantity.negate();
    }

    public Money grossAmount() {
        return price.times(quantity);
    }
}
