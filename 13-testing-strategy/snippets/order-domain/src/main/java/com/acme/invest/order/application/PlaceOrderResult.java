package com.acme.invest.order.application;

public sealed interface PlaceOrderResult {
    String orderId();

    record Accepted(String orderId) implements PlaceOrderResult {}
    record Rejected(String orderId, String reason) implements PlaceOrderResult {}
}
