package com.acme.invest.order.application;

import com.acme.invest.order.domain.FeeCalculator;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;

/**
 * Use case: place an order. Orchestrates ports; the business rules live in the domain types.
 * No Spring annotations here on purpose: the class is wired by a @Configuration in the adapter
 * layer, which keeps this test a plain Mockito unit test (and keeps ArchUnit happy).
 */
public class PlaceOrderService {

    static final Duration MAX_QUOTE_AGE = Duration.ofSeconds(5);
    static final BigDecimal MARKET_BUY_BUFFER = new BigDecimal("1.02"); // reserve 2% above ask for slippage

    private final OrderRepository orders;
    private final OrderEventPublisher events;
    private final QuoteProvider quotes;
    private final CashReservationPort cash;
    private final FeeCalculator fees;
    private final OrderIdGenerator ids;
    private final Clock clock;

    public PlaceOrderService(OrderRepository orders, OrderEventPublisher events, QuoteProvider quotes,
                             CashReservationPort cash, FeeCalculator fees, OrderIdGenerator ids, Clock clock) {
        this.orders = orders;
        this.events = events;
        this.quotes = quotes;
        this.cash = cash;
        this.fees = fees;
        this.ids = ids;
        this.clock = clock;
    }

    public PlaceOrderResult place(PlaceOrderCommand cmd) {
        var order = Order.place(ids.nextId(), cmd.accountId(), cmd.isin(), cmd.side(), cmd.type(),
                cmd.quantity(), cmd.limitPrice(), clock);

        if (cmd.side() == Side.SELL) { // position checks are out of scope for this snippet
            return accept(order.validate(), null);
        }

        var unitPrice = cmd.type() == OrderType.LIMIT ? cmd.limitPrice() : freshAskWithBuffer(cmd.isin());
        if (unitPrice == null) {
            return reject(order, "STALE_QUOTE");
        }
        var notional = unitPrice.times(cmd.quantity(), RoundingMode.UP); // round up: never under-reserve
        var toReserve = notional.plus(fees.commission(notional));

        if (!cash.reserve(cmd.accountId(), order.orderId(), toReserve)) {
            return reject(order, "INSUFFICIENT_FUNDS");
        }
        return accept(order.validate(), toReserve);
    }

    private Money freshAskWithBuffer(String isin) {
        var quote = quotes.latestQuote(isin);
        var age = Duration.between(quote.asOf(), clock.instant());
        if (age.compareTo(MAX_QUOTE_AGE) > 0) {
            return null;
        }
        return quote.ask().times(MARKET_BUY_BUFFER, RoundingMode.UP);
    }

    private PlaceOrderResult accept(Order validated, Money reserved) {
        orders.save(validated);
        events.publish(new OrderEvent.OrderPlaced(validated.orderId(), validated.accountId(), validated.isin(),
                validated.side(), validated.quantity(), reserved, clock.instant()));
        return new PlaceOrderResult.Accepted(validated.orderId());
    }

    private PlaceOrderResult reject(Order order, String reason) {
        var rejected = order.reject();
        orders.save(rejected);
        events.publish(new OrderEvent.OrderRejected(rejected.orderId(), rejected.accountId(), reason, clock.instant()));
        return new PlaceOrderResult.Rejected(rejected.orderId(), reason);
    }
}
