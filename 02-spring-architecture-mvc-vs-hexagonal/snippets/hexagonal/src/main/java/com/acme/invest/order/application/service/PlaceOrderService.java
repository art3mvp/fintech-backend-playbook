package com.acme.invest.order.application.service;

import com.acme.invest.order.application.port.in.PlaceOrderCommand;
import com.acme.invest.order.application.port.in.PlaceOrderResult;
import com.acme.invest.order.application.port.in.PlaceOrderUseCase;
import com.acme.invest.order.application.port.out.BuyingPowerPort;
import com.acme.invest.order.application.port.out.OrderEventPublisher;
import com.acme.invest.order.application.port.out.OrderRepository;
import com.acme.invest.order.application.port.out.ReferencePricePort;
import com.acme.invest.order.application.port.out.UnitOfWork;
import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.Order;
import com.acme.invest.order.domain.model.OrderId;
import com.acme.invest.order.domain.model.OrderType;

import java.time.Clock;

/**
 * Application service: ORCHESTRATION only. It fetches data through outbound ports, asks the
 * aggregate to decide, and persists/publishes the outcome. No business rule lives here: if you
 * see an `if (cash < required)` in this class, it belongs in Order.
 *
 * No Spring annotations: it is instantiated by OrderServiceConfiguration, so this class (and
 * its unit test) compile against plain Java. Clock is injected so tests control time.
 */
public class PlaceOrderService implements PlaceOrderUseCase {

    private final OrderRepository orderRepository;
    private final BuyingPowerPort buyingPowerPort;
    private final ReferencePricePort referencePricePort;
    private final OrderEventPublisher eventPublisher;
    private final UnitOfWork unitOfWork;
    private final Clock clock;

    public PlaceOrderService(OrderRepository orderRepository,
                             BuyingPowerPort buyingPowerPort,
                             ReferencePricePort referencePricePort,
                             OrderEventPublisher eventPublisher,
                             UnitOfWork unitOfWork,
                             Clock clock) {
        this.orderRepository = orderRepository;
        this.buyingPowerPort = buyingPowerPort;
        this.referencePricePort = referencePricePort;
        this.eventPublisher = eventPublisher;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
    }

    @Override
    public PlaceOrderResult placeOrder(PlaceOrderCommand cmd) {
        var now = clock.instant();

        // 1. Create: creation invariants (qty > 0, LIMIT has price...) are enforced by the factory.
        var order = Order.newOrder(OrderId.newId(), cmd.accountId(), cmd.isin(), cmd.side(),
                cmd.type(), cmd.quantity(), cmd.limitPrice(), now);

        // 2. Gather data through ports. Remote calls run BEFORE the transaction starts.
        Money referencePrice = cmd.type() == OrderType.MARKET
                ? referencePricePort.referencePrice(cmd.isin(), cmd.side())
                : null;
        var currency = cmd.type() == OrderType.LIMIT
                ? cmd.limitPrice().currency()
                : referencePrice.currency();
        var buyingPower = buyingPowerPort.buyingPowerFor(cmd.accountId(), cmd.isin(), currency);

        // 3. Decide: the aggregate applies the rule and raises OrderPlaced on success.
        order.validate(buyingPower, referencePrice, now);

        // 4. Persist + publish atomically (atomic only if the publisher adapter is the outbox one).
        return unitOfWork.inTransaction(() -> {
            orderRepository.save(order);
            order.pullEvents().forEach(eventPublisher::publish);
            return new PlaceOrderResult(order.id(), order.status(), order.createdAt());
        });
    }
}
