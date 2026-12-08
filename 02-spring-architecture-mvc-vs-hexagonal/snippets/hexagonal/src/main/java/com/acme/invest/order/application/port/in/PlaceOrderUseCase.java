package com.acme.invest.order.application.port.in;

/**
 * Inbound (driving) port. Describes WHAT the application offers, in domain language.
 * The web adapter, a Kafka consumer or a CLI can all drive it; none of them is visible here.
 *
 * One interface per use case (rather than one fat OrderService interface) keeps each
 * dependency explicit: a controller that only places orders cannot call cancel().
 */
public interface PlaceOrderUseCase {

    PlaceOrderResult placeOrder(PlaceOrderCommand command);
}
