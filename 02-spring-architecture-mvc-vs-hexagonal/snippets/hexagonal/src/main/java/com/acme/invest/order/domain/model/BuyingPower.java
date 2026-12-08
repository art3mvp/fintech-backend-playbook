package com.acme.invest.order.domain.model;

import java.util.Objects;

/**
 * Snapshot of what the account can trade right now, as reported by portfolio-service.
 * availableCash is already expressed in the instrument's currency (FX is portfolio's job).
 * sellableQuantity excludes units reserved by other open SELL orders.
 */
public record BuyingPower(Money availableCash, Quantity sellableQuantity) {
    public BuyingPower {
        Objects.requireNonNull(availableCash, "availableCash");
        Objects.requireNonNull(sellableQuantity, "sellableQuantity");
    }
}
