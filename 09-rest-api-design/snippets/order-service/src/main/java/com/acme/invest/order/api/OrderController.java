package com.acme.invest.order.api;

import com.acme.invest.order.api.dto.CreateOrderRequest;
import com.acme.invest.order.api.dto.OrderMergePatch;
import com.acme.invest.order.api.dto.OrderPageResponse;
import com.acme.invest.order.api.dto.OrderResponse;
import com.acme.invest.order.api.error.ApiExceptions.AccountAccessDeniedException;
import com.acme.invest.order.api.error.ApiExceptions.PreconditionRequiredException;
import com.acme.invest.order.api.http.CursorCodec;
import com.acme.invest.order.api.http.ETags;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderExceptions.OrderNotFoundException;
import com.acme.invest.order.domain.OrderService;
import com.acme.invest.order.domain.OrderService.CancelOutcome;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Orders API, v1. Thin by design: HTTP concerns only (status codes, headers, validation, authorization of the
 * object), business decisions live in {@link OrderService}.
 * <p>
 * Resource layout:
 * <pre>
 *   POST  /v1/accounts/{accountId}/orders      create (Idempotency-Key required, enforced by IdempotencyFilter)
 *   GET   /v1/accounts/{accountId}/orders      list, cursor-paginated, filter by status
 *   GET   /v1/orders/{orderId}                 read one (ETag, conditional GET)
 *   PATCH /v1/orders/{orderId}                 amend a working LIMIT order (merge patch + If-Match)
 *   POST  /v1/orders/{orderId}/cancel          cancel (If-Match), 200 if done, 202 if sent to the market
 * </pre>
 * Collections are nested under the owning account (the scope is explicit and easy to authorize); single orders
 * have one canonical flat URI (order ids are globally unique, and one URI per resource keeps caching and links simple).
 * <p>
 * Bean Validation on @RequestParam/@PathVariable works without @Validated since Spring Framework 6.1
 * (built-in method validation raises HandlerMethodValidationException, rendered as 400 by the advice).
 */
@RestController
public class OrderController {

    private static final int DEFAULT_PAGE_SIZE = 50;

    private final OrderService orders;
    private final AccountAccessPolicy access;
    private final CursorCodec cursors;

    public OrderController(OrderService orders, AccountAccessPolicy access, CursorCodec cursors) {
        this.orders = orders;
        this.access = access;
        this.cursors = cursors;
    }

    @PostMapping(path = "/v1/accounts/{accountId}/orders",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<OrderResponse> create(
            @PathVariable String accountId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request,
            @AuthenticationPrincipal Jwt jwt) {

        requireAccountAccess(jwt, accountId);
        var order = orders.place(OrderApiMapper.toCommand(accountId, request, idempotencyKey));

        // 201 + Location of the canonical resource. Built from the current request so it is correct behind
        // a gateway too (requires server.forward-headers-strategy=framework or a trusted proxy setup).
        var location = ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/v1/orders/{orderId}")
                .buildAndExpand(order.orderId())
                .toUri();
        return ResponseEntity.created(location)
                .eTag(ETags.of(order.version()))
                .body(OrderApiMapper.toResponse(order));
    }

    @GetMapping(path = "/v1/orders/{orderId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<OrderResponse> get(@PathVariable UUID orderId,
                                             @AuthenticationPrincipal Jwt jwt,
                                             WebRequest webRequest) {
        var order = loadOwnedOrder(orderId, jwt);
        var etag = ETags.of(order.version());

        // Handles If-None-Match: sets 304 + ETag on the response and returns true when the client copy is fresh.
        if (webRequest.checkNotModified(etag)) {
            return null;   // Spring writes the 304; returning null is the documented idiom here
        }
        return ResponseEntity.ok()
                .eTag(etag)
                // private: per-customer data must never sit in a shared cache (CDN, corporate proxy).
                // no-cache: the client may store it but must revalidate every time (cheap thanks to the ETag).
                .cacheControl(CacheControl.noCache().cachePrivate())
                .body(OrderApiMapper.toResponse(order));
    }

    @GetMapping(path = "/v1/accounts/{accountId}/orders", produces = MediaType.APPLICATION_JSON_VALUE)
    public OrderPageResponse list(
            @PathVariable String accountId,
            @RequestParam(name = "status", required = false) Set<Order.OrderStatus> statuses,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) @Min(1) @Max(200) int limit,
            @RequestParam(required = false) @Pattern(regexp = "^[A-Za-z0-9_-]{1,512}$") String cursor,
            @AuthenticationPrincipal Jwt jwt) {

        requireAccountAccess(jwt, accountId);
        var statusFilter = statuses == null || statuses.isEmpty()
                ? EnumSet.noneOf(Order.OrderStatus.class)
                : EnumSet.copyOf(statuses);
        var filterFingerprint = fingerprint(accountId, statusFilter);

        var position = cursor == null ? null : cursors.decode(cursor, filterFingerprint);  // InvalidCursor -> 400
        var slice = orders.list(new OrderService.OrderQuery(
                accountId,
                statusFilter,
                position == null ? null : position.createdAt(),
                position == null ? null : position.orderId(),
                limit));

        var items = slice.items().stream().map(OrderApiMapper::toResponse).toList();
        String nextCursor = null;
        String nextLink = null;
        if (slice.hasMore() && !slice.items().isEmpty()) {
            var last = slice.items().getLast();     // Java 21 SequencedCollection
            nextCursor = cursors.encode(new CursorCodec.Position(last.createdAt(), last.orderId()), filterFingerprint);
            nextLink = ServletUriComponentsBuilder.fromCurrentRequest()
                    .replaceQueryParam("cursor", nextCursor)
                    .build()
                    .toUriString();
        }
        return new OrderPageResponse(items, new OrderPageResponse.Page(limit, slice.hasMore(), nextCursor, nextLink));
    }

    @PatchMapping(path = "/v1/orders/{orderId}",
            consumes = "application/merge-patch+json",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<OrderResponse> amend(@PathVariable UUID orderId,
                                               @RequestHeader(name = "If-Match", required = false) String ifMatch,
                                               @RequestBody JsonNode patchDocument,
                                               @AuthenticationPrincipal Jwt jwt) {
        var expectedVersion = requireVersion(ifMatch, orderId, jwt);
        var patch = OrderMergePatch.parse(patchDocument);
        var amended = orders.amend(
                orderId,
                expectedVersion,
                patch.quantity() == null ? null : new BigDecimal(patch.quantity()),
                patch.limitPrice() == null ? null : OrderApiMapper.toMoney(patch.limitPrice()));
        return ResponseEntity.ok()
                .eTag(ETags.of(amended.version()))
                .body(OrderApiMapper.toResponse(amended));
    }

    /**
     * Cancel is modelled as a POST to a sub-resource ("controller resource") because it is a business action with
     * side effects at the exchange, not a field update. DELETE would suggest the order disappears; it does not,
     * it stays queryable with status CANCELLED forever (regulatory record keeping).
     */
    @PostMapping(path = "/v1/orders/{orderId}/cancel", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<OrderResponse> cancel(@PathVariable UUID orderId,
                                                @RequestHeader(name = "If-Match", required = false) String ifMatch,
                                                @AuthenticationPrincipal Jwt jwt) {
        var expectedVersion = requireVersion(ifMatch, orderId, jwt);
        var outcome = orders.cancel(orderId, expectedVersion);
        var body = OrderApiMapper.toResponse(outcome.order());

        return switch (outcome) {
            // Done synchronously: 200 with the final representation.
            case CancelOutcome.Cancelled c -> ResponseEntity.ok()
                    .eTag(ETags.of(c.order().version()))
                    .body(body);
            // Sent to the venue: 202. The order resource itself is the status resource to poll
            // (or wait for the order.cancelled webhook / push notification).
            case CancelOutcome.CancelRequested r -> ResponseEntity.accepted()
                    .location(ServletUriComponentsBuilder.fromCurrentContextPath()
                            .path("/v1/orders/{orderId}").buildAndExpand(orderId).toUri())
                    .eTag(ETags.of(r.order().version()))
                    .header("Retry-After", "1")   // hint for pollers, in seconds
                    .body(body);
        };
    }

    // ---------------------------------------------------------------------------------------------

    private void requireAccountAccess(Jwt jwt, String accountId) {
        if (!access.canAccess(jwt, accountId)) {
            throw new AccountAccessDeniedException();
        }
    }

    /** Loads an order and returns 404 (not 403) if it belongs to someone else: do not confirm it exists. */
    private Order loadOwnedOrder(UUID orderId, Jwt jwt) {
        return orders.find(orderId)
                .filter(o -> access.canAccess(jwt, o.accountId()))
                .orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    /**
     * Ownership check first, then the precondition. If-Match is mandatory for writes on an order: without it,
     * a client acting on a stale screen could cancel/amend an order that has been partially filled meanwhile.
     */
    private long requireVersion(String ifMatch, UUID orderId, Jwt jwt) {
        var current = loadOwnedOrder(orderId, jwt);
        if (ifMatch == null) {
            throw new PreconditionRequiredException();
        }
        // "*" means "if it exists"; we already know it exists, so use the current version.
        return ETags.parseIfMatch(ifMatch).orElse(current.version());
    }

    private static String fingerprint(String accountId, Set<Order.OrderStatus> statuses) {
        // Sorted so that ?status=NEW&status=FILLED and ?status=FILLED&status=NEW produce the same fingerprint.
        return accountId + ":" + statuses.stream().map(Enum::name).sorted().collect(Collectors.joining(","));
    }
}
