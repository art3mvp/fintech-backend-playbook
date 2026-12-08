package com.acme.invest.order.recurring;

public sealed interface ReservationResult {
    record Reserved(String reservationId) implements ReservationResult { }
    record InsufficientCash() implements ReservationResult { }
}
