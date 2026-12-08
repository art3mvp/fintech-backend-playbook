package com.acme.invest.order.adapter.in.web;

import com.acme.invest.order.application.port.in.PlaceOrderUseCase;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Driving adapter: HTTP -> use case. Responsibilities: deserialise, syntactic validation
 * (@Valid), map DTO -> command, call the port, map result -> DTO + status code.
 * It depends on the PlaceOrderUseCase INTERFACE, not on PlaceOrderService.
 *
 * Out of scope here but mandatory in production: authorisation that {accountId} belongs to
 * the caller, and an Idempotency-Key header so client retries cannot create duplicate orders.
 */
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/orders")
class OrderController {

    private final PlaceOrderUseCase placeOrderUseCase;
    private final OrderWebMapper mapper;

    OrderController(PlaceOrderUseCase placeOrderUseCase, OrderWebMapper mapper) {
        this.placeOrderUseCase = placeOrderUseCase;
        this.mapper = mapper;
    }

    @PostMapping
    ResponseEntity<OrderResponse> placeOrder(@PathVariable String accountId,
                                             @Valid @RequestBody PlaceOrderRequest request) {
        var result = placeOrderUseCase.placeOrder(mapper.toCommand(accountId, request));
        var location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{orderId}").buildAndExpand(result.orderId().value()).toUri();
        return ResponseEntity.created(location).body(mapper.toResponse(result));
    }
}
