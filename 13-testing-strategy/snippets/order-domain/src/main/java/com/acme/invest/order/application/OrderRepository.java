package com.acme.invest.order.application;

import com.acme.invest.order.domain.Order;

import java.util.Optional;

public interface OrderRepository {
    void save(Order order);
    Optional<Order> findById(String orderId);
}
