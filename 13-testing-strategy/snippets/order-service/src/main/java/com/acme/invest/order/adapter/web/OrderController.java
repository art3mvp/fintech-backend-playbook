package com.acme.invest.order.adapter.web;

import com.acme.invest.order.application.PlaceOrderCommand;
import com.acme.invest.order.application.PlaceOrderResult;
import com.acme.invest.order.application.PlaceOrderService;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.net.URI;

/** Production code under test in OrderControllerWebMvcTest (kept minimal). */
@RestController
@RequestMapping("/v1/orders")
class OrderController {

    private final PlaceOrderService placeOrder;

    OrderController(PlaceOrderService placeOrder) {
        this.placeOrder = placeOrder;
    }

    record PlaceOrderRequest(
            @NotBlank String accountId,
            @NotBlank @Pattern(regexp = "[A-Z]{2}[A-Z0-9]{9}[0-9]") String isin,
            @NotNull Side side,
            @NotNull OrderType type,
            @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal quantity,
            BigDecimal limitPrice,                 // amounts travel as JSON strings/decimals, never doubles
            @Pattern(regexp = "[A-Z]{3}") String currency) {}

    record PlaceOrderResponse(String orderId, String status) {}

    @PostMapping
    ResponseEntity<?> place(@RequestHeader("Idempotency-Key") String idempotencyKey,
                            @Valid @RequestBody PlaceOrderRequest request) {
        // idempotency-key handling (dedup table) is omitted here; see the API chapter
        var limit = request.limitPrice() == null ? null : Money.of(request.limitPrice().toPlainString(), request.currency());
        var result = placeOrder.place(new PlaceOrderCommand(request.accountId(), request.isin(), request.side(),
                request.type(), request.quantity(), limit));

        return switch (result) {
            case PlaceOrderResult.Accepted accepted -> ResponseEntity
                    .created(URI.create("/v1/orders/" + accepted.orderId()))
                    .body(new PlaceOrderResponse(accepted.orderId(), "ACCEPTED"));
            case PlaceOrderResult.Rejected rejected -> {
                var problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, "Order rejected");
                problem.setProperty("orderId", rejected.orderId());
                problem.setProperty("reason", rejected.reason());
                yield ResponseEntity.unprocessableEntity().body(problem);
            }
        };
    }
}
