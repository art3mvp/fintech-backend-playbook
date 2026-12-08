package com.acme.invest.order.app;

import com.acme.invest.order.config.OrderServiceProperties;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderRepository;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import com.acme.invest.order.pricing.PricingGateway;
import com.acme.invest.order.pricing.Quote;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

/**
 * Application service (use-case orchestration). Deliberately NOT @Transactional at class level:
 * the remote pricing call must happen OUTSIDE a DB transaction, otherwise a slow pricing-service
 * holds a pooled connection (and possibly row locks) for the whole call. With virtual threads the
 * connection pool, not the thread pool, becomes the bottleneck, so this matters even more.
 *
 * The transactional work is in a SEPARATE bean (OrderWriter). Calling a @Transactional method on
 * `this` would bypass the proxy; see antipattern/SelfInvokingOrderService for the broken version.
 */
@Service
public class OrderService {

    private final PricingGateway pricing;
    private final OrderWriter writer;
    private final OrderRepository orders;
    private final OrderServiceProperties props;
    private final Clock clock;

    public OrderService(PricingGateway pricing, OrderWriter writer, OrderRepository orders,
                        OrderServiceProperties props, Clock clock) {
        this.pricing = pricing;
        this.writer = writer;
        this.orders = orders;
        this.props = props;
        this.clock = clock;
    }

    public Order place(PlaceOrderCommand cmd) {
        rejectIfNotAllowed(cmd);                          // 1. cheap checks, no IO
        Quote quote = pricing.latestQuote(cmd.isin());    // 2. remote call, no transaction open
        if (quote.isOlderThan(props.quoteMaxAge(), clock.instant())) {
            throw new OrderRejectedException("STALE_QUOTE", "Quote for " + cmd.isin() + " is too old");
        }
        checkNotional(cmd, quote);
        return writer.saveNew(cmd);                       // 3. short transaction through the proxy
    }

    /** readOnly: Hibernate skips dirty checking/flush; some drivers/routers can send it to a replica. */
    @Transactional(readOnly = true)
    public Order get(UUID orderId, UUID accountId) {
        return orders.findByOrderIdAndAccountId(orderId, accountId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    public Order cancel(UUID orderId, UUID accountId) {
        return writer.cancel(orderId, accountId);
    }

    private void rejectIfNotAllowed(PlaceOrderCommand cmd) {
        if (!props.supportedCurrencies().contains(cmd.currency())) {
            throw new OrderRejectedException("UNSUPPORTED_CURRENCY", "Currency " + cmd.currency() + " not supported");
        }
        if (cmd.type() == OrderType.MARKET && !props.marketOrdersEnabled()) {
            throw new OrderRejectedException("MARKET_ORDERS_DISABLED", "Market orders are disabled");
        }
    }

    private void checkNotional(PlaceOrderCommand cmd, Quote quote) {
        // Price used for the risk check: the limit for LIMIT orders, otherwise the side we would cross.
        Money unitPrice = switch (cmd.type()) {
            case LIMIT -> new Money(cmd.limitPrice(), cmd.currency());
            case MARKET -> cmd.side() == Side.BUY ? quote.ask() : quote.bid();
        };
        if (!unitPrice.currency().equals(cmd.currency())) {
            // FX conversion belongs to pricing-service; here we refuse rather than guess.
            throw new OrderRejectedException("CURRENCY_MISMATCH", "Instrument trades in " + unitPrice.currency());
        }
        Money notional = unitPrice.times(cmd.quantity());
        Money limit = new Money(props.limits().maxNotionalPerOrder(), cmd.currency());
        if (notional.isGreaterThan(limit)) {
            throw new OrderRejectedException("NOTIONAL_LIMIT", "Order notional exceeds " + limit.amount());
        }
    }
}
