package com.acme.invest.order.controller.dto;

import com.acme.invest.order.entity.OrderEntity;

import java.time.Instant;
import java.util.UUID;

public record OrderResponse(UUID orderId, String status, Instant createdAt) {

    public static OrderResponse from(OrderEntity e) {
        return new OrderResponse(e.getId(), e.getStatus().name(), e.getCreatedAt());
    }
}
