package com.acme.invest.order.application.port.in;

import com.acme.invest.order.domain.model.AccountId;
import com.acme.invest.order.domain.model.Isin;
import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.OrderType;
import com.acme.invest.order.domain.model.Quantity;
import com.acme.invest.order.domain.model.Side;

import java.util.Objects;

/**
 * Input of the use case, already expressed in domain types. Building it (from JSON, from a
 * Kafka record...) is the adapter's job, so a malformed ISIN fails in the adapter and the
 * use case only ever sees well-formed values. Business rules (buying power, LIMIT needs a
 * price) are NOT checked here: they belong to the aggregate.
 */
public record PlaceOrderCommand(
        AccountId accountId,
        Isin isin,
        Side side,
        OrderType type,
        Quantity quantity,
        Money limitPrice) {   // nullable: only for LIMIT

    public PlaceOrderCommand {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(isin, "isin");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(quantity, "quantity");
    }
}
