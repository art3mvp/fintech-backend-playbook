package com.acme.invest.order.domain.model;

import java.util.Objects;
import java.util.UUID;

/** Typed id: the compiler stops you passing an AccountId where an OrderId is expected. */
public record OrderId(UUID value) {

    public OrderId {
        Objects.requireNonNull(value, "value");
    }

    public static OrderId newId() {
        return new OrderId(UUID.randomUUID());
    }

    public static OrderId of(String value) {
        return new OrderId(UUID.fromString(value));
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
