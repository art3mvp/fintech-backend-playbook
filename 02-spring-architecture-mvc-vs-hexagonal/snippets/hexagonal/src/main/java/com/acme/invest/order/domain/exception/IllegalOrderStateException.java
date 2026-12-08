package com.acme.invest.order.domain.exception;

import com.acme.invest.order.domain.model.OrderId;
import com.acme.invest.order.domain.model.OrderStatus;

public class IllegalOrderStateException extends OrderDomainException {

    public IllegalOrderStateException(OrderId orderId, OrderStatus from, OrderStatus to) {
        super("Order " + orderId + " cannot move from " + from + " to " + to);
    }

    @Override
    public String code() {
        return "ILLEGAL_ORDER_STATE";
    }
}
