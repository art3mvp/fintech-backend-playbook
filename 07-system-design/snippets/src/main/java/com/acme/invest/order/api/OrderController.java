package com.acme.invest.order.api;

import com.acme.invest.order.app.PlaceOrderService;
import com.acme.invest.order.app.PlaceOrderService.PlaceOrderCommand;
import com.acme.invest.order.domain.Order;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * POST /v1/accounts/{accountId}/orders with a mandatory Idempotency-Key header.
 *
 * Contract (what you say out loud):
 *  - 202 Accepted + Location: the order is durably recorded as NEW; validation (cash reservation)
 *    and routing continue asynchronously. The client follows status via GET or the order stream.
 *  - Same key + same body  -> same 202 response, header Idempotent-Replayed: true. No second order.
 *  - Same key + other body -> 422 (client bug: key reuse). Missing key -> 400 (Spring does this for a
 *    required header). These codes follow the IETF httpapi Idempotency-Key draft.
 *  - Synchronous business rejections (market closed, obviously insufficient buying power) -> 422
 *    problem+json and NOTHING is stored, so a retry is re-evaluated: no side effect happened.
 * REST conventions in general: ../09-rest-api-design/.
 */
@RestController
@Validated
@RequestMapping("/v1/accounts/{accountId}/orders")
public class OrderController {

    private final PlaceOrderService placeOrderService;

    public OrderController(PlaceOrderService placeOrderService) { // constructor injection
        this.placeOrderService = placeOrderService;
    }

    public record PlaceOrderRequest(
            @NotNull @Pattern(regexp = "[A-Z]{2}[A-Z0-9]{9}[0-9]") String isin,
            @NotNull Order.Side side,
            @NotNull Order.OrderType type,
            @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal quantity,
            @DecimalMin(value = "0", inclusive = false) BigDecimal limitPrice,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String priceCurrency,
            @NotNull @Pattern(regexp = "DAY|GTC") String timeInForce) {}

    public record OrderResponse(UUID orderId, String status, BigDecimal quantity,
                                BigDecimal filledQuantity, Instant createdAt) {
        static OrderResponse from(Order o) {
            return new OrderResponse(o.orderId(), o.status().name(), o.quantity(), o.filledQuantity(), o.createdAt());
        }
    }

    @PostMapping
    public ResponseEntity<OrderResponse> placeOrder(
            @PathVariable UUID accountId,
            @RequestHeader("Idempotency-Key") @Size(min = 8, max = 64) String idempotencyKey,
            @Valid @RequestBody PlaceOrderRequest body) {

        // Authorization (caller owns accountId) is enforced by a method-security check / gateway, omitted here.
        var result = placeOrderService.place(new PlaceOrderCommand(accountId, idempotencyKey, body.isin(),
                body.side(), body.type(), body.quantity(), body.limitPrice(), body.priceCurrency(), body.timeInForce()));

        return ResponseEntity
                .accepted()
                .location(URI.create("/v1/accounts/%s/orders/%s".formatted(accountId, result.order().orderId())))
                .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
                .body(OrderResponse.from(result.order()));
    }
}
