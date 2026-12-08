package com.acme.invest.order.observability;

import com.acme.invest.order.domain.Fill;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.Order.RejectionReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Business metrics for order-service.
 *
 * Rules applied here (the same rules you should defend in an interview):
 *  - Every tag value comes from a closed, small set (enums, venue MIC, currency). Never orderId,
 *    accountId, ISIN or an exception message: each distinct value is a new time series.
 *  - Names are dot-separated and unit-less; Micrometer renders them per backend
 *    (Prometheus: acme_orders_placed_total, acme_order_time_to_fill_seconds_bucket, ...).
 *  - Meters are built once (or through a MeterProvider) instead of on every call, so the hot path
 *    does not pay for builder allocation and registry lookups more than necessary.
 */
@Component
public class OrderMetrics {

    private final Meter.MeterProvider<Counter> ordersPlaced;
    private final Meter.MeterProvider<Counter> ordersRejected;
    private final Meter.MeterProvider<Counter> sagaFailures;
    private final Meter.MeterProvider<Timer> timeToFill;
    private final Meter.MeterProvider<DistributionSummary> orderNotional;

    public OrderMetrics(MeterRegistry registry) {
        // MeterProvider (Micrometer 1.12+): build the static part once, add the dynamic tags per call.
        this.ordersPlaced = Counter.builder("acme.orders.placed")
                .description("Orders accepted by order-service (passed validation)")
                .withRegistry(registry);

        this.ordersRejected = Counter.builder("acme.orders.rejected")
                .description("Orders rejected, by closed-set reason")
                .withRegistry(registry);

        this.sagaFailures = Counter.builder("acme.saga.failures")
                .description("Order saga steps that ended in compensation or a terminal failure")
                .withRegistry(registry);

        // Time-to-fill is THE customer-facing latency of a broker: not the HTTP call, but how long
        // until the order is actually executed. Publish a histogram so p95/p99 can be aggregated
        // across instances (client-side percentiles cannot be averaged), and SLO buckets so
        // "fraction of fills under 2s" is a cheap counter ratio.
        this.timeToFill = Timer.builder("acme.order.time.to.fill")
                .description("Time from order acceptance to final fill")
                .publishPercentileHistogram()
                .serviceLevelObjectives(Duration.ofMillis(500), Duration.ofSeconds(2), Duration.ofSeconds(5))
                .minimumExpectedValue(Duration.ofMillis(10))
                .maximumExpectedValue(Duration.ofMinutes(5))   // caps the number of histogram buckets
                .withRegistry(registry);

        // Notional is converted to double ONLY for telemetry. Metrics are approximate by nature;
        // money used for accounting stays BigDecimal and never comes from a metric.
        this.orderNotional = DistributionSummary.builder("acme.order.notional")
                .description("Order notional value in the order currency")
                .baseUnit("currency_units")
                .publishPercentileHistogram()
                .withRegistry(registry);
    }

    public void orderPlaced(Order order) {
        ordersPlaced.withTags(
                "side", order.side().name(),
                "type", order.type().name()).increment();

        if (order.limitPrice() != null) {
            var notional = order.limitPrice().multiply(order.quantity());
            orderNotional.withTags("currency", order.currency().getCurrencyCode())
                    .record(notional.doubleValue());
        }
    }

    public void orderRejected(Order order, RejectionReason reason) {
        ordersRejected.withTags(
                "type", order.type().name(),
                "reason", reason.name()).increment();
    }

    public void sagaStepFailed(String saga, String step) {
        // saga/step are code constants such as ("place-order", "reserve-cash"), never user input.
        sagaFailures.withTags("saga", saga, "step", step).increment();
    }

    public void orderFilled(Order order, Fill finalFill) {
        Duration elapsed = Duration.between(order.createdAt(), finalFill.executedAt());
        if (elapsed.isNegative()) {
            // Clock skew between services: do not poison the histogram with negative values.
            elapsed = Duration.ZERO;
        }
        timeToFill.withTags(
                "type", order.type().name(),
                "venue", finalFill.venue()).record(elapsed);
    }
}
