package com.acme.invest.order.application.fakes;

import com.acme.invest.order.application.port.out.OrderRepository;
import com.acme.invest.order.domain.model.Order;
import com.acme.invest.order.domain.model.OrderId;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * FAKE (a working, simplified implementation), not a mock. Tests assert on resulting STATE
 * ("an order is stored") instead of on interactions ("save() was called with ..."), so they
 * survive refactorings of the service internals. Reusable across every use-case test.
 */
public class InMemoryOrderRepository implements OrderRepository {

    private final Map<OrderId, Order> store = new ConcurrentHashMap<>();

    @Override
    public void save(Order order) {
        store.put(order.id(), order);
    }

    @Override
    public Optional<Order> findById(OrderId orderId) {
        return Optional.ofNullable(store.get(orderId));
    }

    public Collection<Order> all() {
        return List.copyOf(store.values());
    }
}
