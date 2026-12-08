package com.acme.invest.order.antipattern;

import com.acme.invest.order.app.PlaceOrderCommand;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderPlacedEvent;
import com.acme.invest.order.domain.OrderRepository;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.pricing.PricingGateway;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

/**
 * TEACHING ONLY - the classic self-invocation bug. Intentionally has no @Service annotation;
 * OrderPlacementIntegrationTest @Imports it to prove the bug.
 *
 * What the author expected: place() is non-transactional (good, the pricing call is outside the tx)
 * and persist() runs in a transaction.
 *
 * What actually happens: place() calls this.persist(). `this` is the raw target object, not the
 * CGLIB proxy, so TransactionInterceptor never runs. Consequences, all silent:
 *  1. orders.save() still "works" because SimpleJpaRepository has its own @Transactional, so the row
 *     is committed in a tiny tx of its own. Nobody notices in a happy-path test.
 *  2. publishEvent() is called with NO transaction active, so the @TransactionalEventListener
 *     (Kafka publisher) is skipped: the order exists, but orders.v1 never hears about it.
 *  3. If persist() did two writes, they would commit separately: no atomicity.
 *
 * Fixes, in order of preference:
 *  a. Move the transactional method to another bean (OrderService -> OrderWriter). Clear boundaries.
 *  b. Use TransactionTemplate programmatically inside this class (explicit, no proxy needed).
 *  c. Inject the proxy of yourself (@Lazy self-reference or ObjectProvider<Self>). Works, but hides
 *     the design problem and confuses readers.
 *  d. AspectJ weaving (mode = ASPECTJ). Real fix at the bytecode level, rarely worth the build cost.
 */
public class SelfInvokingOrderService {

    private final PricingGateway pricing;
    private final OrderRepository orders;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public SelfInvokingOrderService(PricingGateway pricing, OrderRepository orders,
                                    ApplicationEventPublisher events, Clock clock) {
        this.pricing = pricing;
        this.orders = orders;
        this.events = events;
        this.clock = clock;
    }

    public Order place(PlaceOrderCommand cmd) {
        pricing.latestQuote(cmd.isin());
        return persist(cmd);              // BUG: same as this.persist(cmd) -> bypasses the proxy
    }

    @Transactional                        // never applied when called from place()
    public Order persist(PlaceOrderCommand cmd) {
        Instant now = clock.instant();
        Order order = Order.newOrder(cmd.accountId(), cmd.isin(), cmd.side(), cmd.type(),
                cmd.quantity(), cmd.limitPrice(), cmd.currency(), now);
        order.transitionTo(OrderStatus.VALIDATED);
        orders.save(order);
        events.publishEvent(OrderPlacedEvent.from(order, now)); // no tx -> AFTER_COMMIT listener skipped
        return order;
    }
}
