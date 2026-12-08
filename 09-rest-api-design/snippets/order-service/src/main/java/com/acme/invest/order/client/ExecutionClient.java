package com.acme.invest.order.client;

import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Client of execution-service. Shows the two client-side patterns that matter most:
 * <ol>
 *   <li>Retrying a NON-idempotent POST safely, thanks to an Idempotency-Key.</li>
 *   <li>Consuming a cursor-paginated collection.</li>
 * </ol>
 */
@Component
public class ExecutionClient {

    private final RestClient http;
    private final Retry routeRetry;

    public ExecutionClient(@Qualifier("executionRestClient") RestClient http) {
        this.http = http;
        // A POST may be retried on timeouts and 5xx ONLY because the key makes it idempotent on the server.
        // 409 here means "same key still being processed": retrying with the same key is exactly right.
        this.routeRetry = Retry.of("execution-route", RetryConfig.custom()
                .maxAttempts(4)
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(Duration.ofMillis(200), 2.0, 0.5))
                .retryOnException(HttpClientsConfig.isTransient().or(t -> t instanceof HttpClientErrorException.Conflict))
                .build());
    }

    public record RouteRequest(UUID orderId, String isin, String side, String quantity, String limitPrice, String currency) {
    }

    public record RouteAccepted(String routeId, String status) {
    }

    /**
     * The key is DERIVED from the order id, not random per call. A random UUID generated inside this method
     * would be different after a process restart, and the retry after the restart would route the order twice.
     * Deterministic key = the same logical operation always carries the same key, across retries and restarts.
     */
    public RouteAccepted route(RouteRequest request) {
        var idempotencyKey = "route-" + request.orderId();
        return Retry.decorateSupplier(routeRetry, () -> http.post()
                        .uri("/v1/routes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", idempotencyKey)
                        .body(request)
                        .retrieve()
                        .body(RouteAccepted.class))
                .get();
    }

    // ---- pagination ------------------------------------------------------------------------------------

    public record Fill(String fillId, String quantity, String price, String currency, Instant executedAt) {
    }

    record FillPage(List<Fill> items, Page page) {
        record Page(boolean hasMore, String nextCursor) {
        }
    }

    private static final int MAX_PAGES = 1_000;   // safety valve against a server bug returning hasMore forever

    /**
     * All fills of an order as a Stream. The first page is fetched when fills() is called (it is the seed);
     * every further page only when the consumer actually needs it, so findFirst()/limit() stop the HTTP calls early.
     * Stream.iterate(seed, hasNext, next) expresses "fetch until there is no next cursor" without a mutable loop.
     * The cursor is passed back verbatim: clients never construct or decode cursors.
     */
    public Stream<Fill> fills(UUID orderId) {
        return Stream.iterate(
                        fetchFillPage(orderId, null),
                        page -> page != null,
                        page -> page.page().hasMore() ? fetchFillPage(orderId, page.page().nextCursor()) : null)
                .limit(MAX_PAGES)
                .flatMap(page -> page.items().stream());
    }

    private FillPage fetchFillPage(UUID orderId, String cursor) {
        return http.get()
                .uri(b -> {
                    b.path("/v1/orders/{orderId}/fills").queryParam("limit", 200);
                    if (cursor != null) {
                        b.queryParam("cursor", cursor);   // UriBuilder encodes it
                    }
                    return b.build(orderId);
                })
                .retrieve()
                .body(FillPage.class);
    }
}
