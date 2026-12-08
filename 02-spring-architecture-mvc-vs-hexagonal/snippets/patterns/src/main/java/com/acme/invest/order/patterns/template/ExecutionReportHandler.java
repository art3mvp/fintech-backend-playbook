package com.acme.invest.order.patterns.template;

import com.acme.invest.order.application.port.out.OrderRepository;
import com.acme.invest.order.domain.model.OrderId;

/** Concrete step: apply a fill from execution-service (topic executions.v1) to the order. */
public class ExecutionReportHandler extends AbstractIdempotentEventHandler<ExecutionReportHandler.FillReceived> {

    public record FillReceived(String orderId, String filledQuantity, String price, String currency) {
    }

    private final OrderRepository orders;

    public ExecutionReportHandler(ProcessedEventStore store, OrderRepository orders) {
        super(store);
        this.orders = orders;
    }

    @Override
    protected void doHandle(FillReceived fill) {
        var order = orders.findById(OrderId.of(fill.orderId()))
                .orElseThrow(() -> new IllegalStateException("Unknown order " + fill.orderId()));
        // order.applyFill(...) would live on the aggregate; omitted to keep the example focused.
        orders.save(order);
    }
}
