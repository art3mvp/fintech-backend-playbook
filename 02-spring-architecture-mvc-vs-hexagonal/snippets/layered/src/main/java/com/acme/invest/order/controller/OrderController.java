package com.acme.invest.order.controller;

import com.acme.invest.order.controller.dto.OrderResponse;
import com.acme.invest.order.controller.dto.PlaceOrderRequest;
import com.acme.invest.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/** Same HTTP contract as the hexagonal version; depends on the concrete OrderService class. */
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public ResponseEntity<OrderResponse> placeOrder(@PathVariable String accountId,
                                                    @Valid @RequestBody PlaceOrderRequest request) {
        var response = orderService.placeOrder(accountId, request); // DTO goes straight into the service
        return ResponseEntity
                .created(URI.create("/api/v1/accounts/" + accountId + "/orders/" + response.orderId()))
                .body(response);
    }
}
