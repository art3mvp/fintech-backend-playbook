package com.acme.invest.order.application.fakes;

import com.acme.invest.order.application.port.out.OrderEventPublisher;
import com.acme.invest.order.domain.event.OrderEvent;

import java.util.ArrayList;
import java.util.List;

/** Records published events so tests can assert on them. */
public class RecordingOrderEventPublisher implements OrderEventPublisher {

    private final List<OrderEvent> published = new ArrayList<>();

    @Override
    public void publish(OrderEvent event) {
        published.add(event);
    }

    public List<OrderEvent> published() {
        return List.copyOf(published);
    }
}
