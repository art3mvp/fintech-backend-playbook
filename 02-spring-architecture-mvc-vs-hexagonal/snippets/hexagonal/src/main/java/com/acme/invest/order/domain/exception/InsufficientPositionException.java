package com.acme.invest.order.domain.exception;

import com.acme.invest.order.domain.model.OrderId;
import com.acme.invest.order.domain.model.Quantity;

public class InsufficientPositionException extends OrderDomainException {

    public InsufficientPositionException(OrderId orderId, Quantity requested, Quantity sellable) {
        super("Order " + orderId + " sells " + requested.value().toPlainString()
                + " units but only " + sellable.value().toPlainString() + " are sellable");
    }

    @Override
    public String code() {
        return "INSUFFICIENT_POSITION";
    }
}
