package com.acme.invest.order.api;

import com.acme.invest.audit.Audited;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Every endpoint that takes an accountId checks ownership BEFORE doing anything (BOLA / IDOR, API1:2023).
 *
 * The SpEL "@accountAccess.canTrade(authentication, #accountId)" calls the AccountAccessGuard bean with the
 * verified Authentication and the method argument. #accountId resolves by parameter name, which needs the
 * -parameters compiler flag (the Spring Boot Maven/Gradle plugins configure it).
 *
 * For an endpoint addressed only by orderId (GET /v1/orders/{orderId}) the safe pattern is to scope the query:
 * findByOrderIdAndAccountIdIn(orderId, accountsOfCaller). Loading the order first and checking afterwards
 * works too, but it is easy to forget on the next endpoint someone adds.
 */
@RestController
@RequestMapping("/v1/accounts/{accountId}/orders")
@Validated
public class OrderController {

    private final OrderApplicationService orders;

    public OrderController(OrderApplicationService orders) {
        this.orders = orders;
    }

    @PostMapping
    @PreAuthorize("@accountAccess.canTrade(authentication, #accountId)")
    @Audited(action = "ORDER_PLACE", target = "#accountId")
    public ResponseEntity<OrderResponse> place(@PathVariable UUID accountId,
                                               @RequestHeader("Idempotency-Key")
                                               @Pattern(regexp = "[A-Za-z0-9-]{8,64}") String idempotencyKey,
                                               @Valid @RequestBody PlaceOrderRequest request) {
        return orders.place(accountId, idempotencyKey, request);
    }

    @GetMapping
    @PreAuthorize("@accountAccess.canView(authentication, #accountId)")
    public List<OrderResponse> list(@PathVariable UUID accountId,
                                    @RequestParam(defaultValue = "createdAt") String sort,
                                    @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) { // bounded page size (API4:2023)
        return orders.list(accountId, sort, limit);
    }

    @GetMapping("/{orderId}")
    @PreAuthorize("@accountAccess.canView(authentication, #accountId)")
    public OrderResponse get(@PathVariable UUID accountId, @PathVariable UUID orderId) {
        // The repository query is WHERE order_id = ? AND account_id = ?: an orderId from another account is "not found".
        return orders.get(accountId, orderId);
    }

    /** Outbound representation: explicit fields only (no internal routing venue, no risk flags). */
    public record OrderResponse(UUID orderId, String clientOrderId, String isin, String side, String type,
                                String quantity, String limitPrice, String status, String createdAt) { }

    /** Application service port; implementation lives in the order module. */
    public interface OrderApplicationService {
        ResponseEntity<OrderResponse> place(UUID accountId, String idempotencyKey, PlaceOrderRequest request);
        List<OrderResponse> list(UUID accountId, String sort, int limit);
        OrderResponse get(UUID accountId, UUID orderId);
    }
}
