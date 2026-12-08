package com.acme.invest.order.domain.exception;

import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.OrderId;

public class InsufficientBuyingPowerException extends OrderDomainException {

    public InsufficientBuyingPowerException(OrderId orderId, Money required, Money available) {
        super("Order " + orderId + " needs " + required + " but only " + available + " is available");
    }

    @Override
    public String code() {
        return "INSUFFICIENT_BUYING_POWER";
    }
}
