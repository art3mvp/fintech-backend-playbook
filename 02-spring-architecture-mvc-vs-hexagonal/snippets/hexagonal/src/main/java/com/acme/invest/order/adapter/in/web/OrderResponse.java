package com.acme.invest.order.adapter.in.web;

import java.time.Instant;

record OrderResponse(String orderId, String status, Instant createdAt) {
}
