package com.acme.invest.order.domain;

public final class IllegalOrderTransitionException extends RuntimeException {
    private final OrderStatus from;
    private final OrderStatus to;

    public IllegalOrderTransitionException(String orderId, OrderStatus from, OrderStatus to) {
        super("Order %s cannot move from %s to %s".formatted(orderId, from, to));
        this.from = from;
        this.to = to;
    }

    public OrderStatus from() { return from; }
    public OrderStatus to()   { return to; }
}
