package com.acme.invest.order.web;

import com.acme.invest.idempotency.Idempotent;
import com.acme.invest.order.app.OrderService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Thin controller: HTTP <-> DTO mapping, validation trigger, authorization. No business logic,
 * no @Transactional (transactions belong to the application layer).
 */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderService orders;

    public OrderController(OrderService orders) {
        this.orders = orders;
    }

    /**
     * Placing an order is not naturally idempotent: a client retry after a timeout would create a
     * second order. @Idempotent (from acme-idempotency-spring-boot-starter) replays the first response
     * for a repeated Idempotency-Key. Aspect order: method security runs first, then idempotency.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Idempotent
    @PreAuthorize("@accountAccess.owns(authentication, #request.accountId())")
    public OrderResponse place(@Valid @RequestBody OrderRequest request) {
        return OrderResponse.from(orders.place(request.toCommand()));
    }

    @GetMapping("/{orderId}")
    @PreAuthorize("@accountAccess.owns(authentication, #accountId)")
    public OrderResponse get(@PathVariable UUID orderId, @RequestParam UUID accountId) {
        return OrderResponse.from(orders.get(orderId, accountId));
    }

    @DeleteMapping("/{orderId}")
    @PreAuthorize("@accountAccess.owns(authentication, #accountId)")
    public OrderResponse cancel(@PathVariable UUID orderId, @RequestParam UUID accountId) {
        return OrderResponse.from(orders.cancel(orderId, accountId));
    }
}
