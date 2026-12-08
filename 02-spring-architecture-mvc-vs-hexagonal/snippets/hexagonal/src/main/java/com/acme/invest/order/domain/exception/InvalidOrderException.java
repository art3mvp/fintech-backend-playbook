package com.acme.invest.order.domain.exception;

public class InvalidOrderException extends OrderDomainException {

    public InvalidOrderException(String message) {
        super(message);
    }

    @Override
    public String code() {
        return "ORDER_INVALID";
    }
}
