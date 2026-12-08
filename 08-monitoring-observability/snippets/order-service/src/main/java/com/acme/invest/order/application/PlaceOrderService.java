package com.acme.invest.order.application;

import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.Order.OrderStatus;
import com.acme.invest.order.domain.Order.RejectionReason;
import com.acme.invest.order.observability.OrderMetrics;
import com.acme.invest.order.pricing.PricingClient;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * Shows the Observation API: ONE instrumentation call produces
 *  - a Timer "acme.order.place" (count, sum, max, plus an "error" tag) and a LongTaskTimer
 *    "acme.order.place.active" for in-flight calls,
 *  - a span "place-order" (child of the HTTP server span, so it shares the traceId),
 *  - traceId/spanId in the MDC of every log line written inside observe(...).
 *
 * Low-cardinality key values become metric tags AND span attributes.
 * High-cardinality key values become span attributes ONLY (safe for ids).
 */
@Service
public class PlaceOrderService {

    private static final Logger log = LoggerFactory.getLogger(PlaceOrderService.class);

    private final ObservationRegistry observationRegistry;
    private final OrderMetrics metrics;
    private final PricingClient pricingClient;
    private final OrderRepository orders;

    public PlaceOrderService(ObservationRegistry observationRegistry,
                             OrderMetrics metrics,
                             PricingClient pricingClient,
                             OrderRepository orders) {
        this.observationRegistry = observationRegistry;
        this.metrics = metrics;
        this.pricingClient = pricingClient;
        this.orders = orders;
    }

    public Order place(Order newOrder) {
        var observation = Observation.createNotStarted("acme.order.place", observationRegistry)
                .contextualName("place-order")
                .lowCardinalityKeyValue("order.side", newOrder.side().name())
                .lowCardinalityKeyValue("order.type", newOrder.type().name())
                .highCardinalityKeyValue("order.id", newOrder.orderId().toString())
                // accountId is a pseudonymous internal id, acceptable on a span. Never names/emails.
                .highCardinalityKeyValue("account.id", newOrder.accountId());

        return observation.observe(() -> {
            Order result = validateAndSave(newOrder);
            // Outcome known only at the end; still a closed set (VALIDATED | REJECTED), so it can be
            // a metric tag. The collector's tail sampler keeps every REJECTED trace.
            observation.lowCardinalityKeyValue("acme.order.outcome", result.status().name());
            return result;
        });
    }

    private Order validateAndSave(Order order) {
        var rejection = validate(order);
        if (rejection != null) {
            metrics.orderRejected(order, rejection);
            // Business rejections are expected outcomes: INFO, not ERROR. ERROR pages people.
            log.atInfo()
                    .setMessage("Order rejected")
                    .addKeyValue("orderId", order.orderId())
                    .addKeyValue("reason", rejection)
                    .log();
            return orders.save(order.withStatus(OrderStatus.REJECTED));
        }
        var saved = orders.save(order.withStatus(OrderStatus.VALIDATED));
        metrics.orderPlaced(saved);
        // Structured key-values end up as JSON members with Spring Boot structured logging.
        log.atInfo()
                .setMessage("Order accepted")
                .addKeyValue("orderId", saved.orderId())
                .addKeyValue("type", saved.type())
                .log();
        return saved;
    }

    private RejectionReason validate(Order order) {
        if (order.type() == Order.OrderType.LIMIT) {
            // Calls pricing-service; that call is its own child span thanks to @Observed + RestClient.
            BigDecimal reference = pricingClient.referencePrice(order.isin());
            BigDecimal collar = reference.multiply(new BigDecimal("0.10"));
            if (order.limitPrice().subtract(reference).abs().compareTo(collar) > 0) {
                return RejectionReason.PRICE_COLLAR_BREACHED;
            }
        }
        return null;
    }

    /** Port to persistence; implemented elsewhere (JPA/JDBC chapter). */
    public interface OrderRepository {
        Order save(Order order);
    }
}
