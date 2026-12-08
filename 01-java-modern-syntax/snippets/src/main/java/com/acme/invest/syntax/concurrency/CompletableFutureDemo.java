package com.acme.invest.syntax.concurrency;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * CompletableFuture composition for a portfolio valuation in portfolio-service:
 * fetch positions, quotes (pricing-service) and FX rates in parallel, then combine.
 *
 * Map of the API (say it like this):
 *   supplyAsync      start async work that returns a value
 *   thenApply        sync transform of the result            (like Stream.map)
 *   thenCompose      chain another async call                (like flatMap; avoids CF<CF<T>>)
 *   thenCombine      join two INDEPENDENT futures            (fan-in of 2)
 *   allOf / anyOf    fan-in of N (allOf returns CF<Void>: read results with join() afterwards)
 *   exceptionally    recover from an error with a fallback value
 *   handle           see (result, error) and return a value either way
 *   whenComplete     side effect (logging/metrics), does NOT change the result
 *   orTimeout / completeOnTimeout (Java 9) deadlines
 */
public class CompletableFutureDemo {

    record Position(String isin, long qty, String currency) {}
    record Quote(String isin, BigDecimal price) {}

    // Simulated remote clients (would be HTTP/gRPC clients in real life).
    static List<Position> loadPositions(String accountId) {
        sleep(100);
        return List.of(new Position("US0378331005", 10, "USD"), new Position("DE0007164600", 20, "EUR"));
    }

    static Quote loadQuote(String isin) {
        sleep(100);
        return switch (isin) {
            case "US0378331005" -> new Quote(isin, new BigDecimal("190.00"));
            case "DE0007164600" -> new Quote(isin, new BigDecimal("120.50"));
            default -> throw new IllegalArgumentException("no quote for " + isin);
        };
    }

    static BigDecimal loadFxToEur(String currency) {
        sleep(100);
        return currency.equals("EUR") ? BigDecimal.ONE : new BigDecimal("0.9200");
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // always restore the interrupt flag
            throw new IllegalStateException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        // Always pass your own executor for I/O. The default (ForkJoinPool.commonPool) is sized for CPU work
        // and is shared with parallel streams. Java 21: a virtual-thread executor is a good fit for blocking I/O.
        try (ExecutorService io = Executors.newVirtualThreadPerTaskExecutor()) {
            long start = System.nanoTime();

            // 1. thenCompose: positions THEN (dependent) quotes for each position, in parallel (fan-out).
            CompletableFuture<BigDecimal> valuationEur = CompletableFuture
                    .supplyAsync(() -> loadPositions("ACC-1"), io)
                    .thenCompose(positions -> {
                        List<CompletableFuture<BigDecimal>> perPosition = positions.stream()
                                .map(p -> CompletableFuture.supplyAsync(() -> loadQuote(p.isin()), io)
                                        // 2. thenCombine: quote and FX are independent -> run both, combine.
                                        .thenCombine(CompletableFuture.supplyAsync(() -> loadFxToEur(p.currency()), io),
                                                (quote, fx) -> quote.price().multiply(BigDecimal.valueOf(p.qty())).multiply(fx)))
                                .toList();
                        // 3. allOf: wait for all, then join() each (already complete, so join() doesn't block).
                        return CompletableFuture.allOf(perPosition.toArray(CompletableFuture[]::new))
                                .thenApply(v -> perPosition.stream().map(CompletableFuture::join)
                                        .reduce(BigDecimal.ZERO, BigDecimal::add));
                    })
                    .thenApply(total -> total.setScale(2, RoundingMode.HALF_EVEN));

            System.out.println("valuation EUR: " + valuationEur.get(2, TimeUnit.SECONDS)); // bounded wait
            long ms = (System.nanoTime() - start) / 1_000_000;
            // Sequential would be 100 + 2 * (100 + 100) = 500 ms. Parallel ~200 ms.
            System.out.println("parallel faster than sequential: " + (ms < 450));

            // 4. Error handling: exceptionally gives a fallback; the cause is wrapped in CompletionException.
            BigDecimal price = CompletableFuture.supplyAsync(() -> loadQuote("XX0000000000"), io)
                    .thenApply(Quote::price)
                    .exceptionally(ex -> {
                        System.out.println("fallback because: " + ex.getClass().getSimpleName()
                                + " / " + ex.getCause().getMessage());
                        return BigDecimal.ZERO;
                    })
                    .join();
            System.out.println("price with fallback: " + price);

            // 5. handle: always runs, sees either result or error.
            String status = CompletableFuture.supplyAsync(() -> loadQuote("US0378331005"), io)
                    .handle((q, ex) -> ex == null ? "OK " + q.price() : "FAILED " + ex.getMessage())
                    .join();
            System.out.println(status);

            // 6. join() vs get(): join throws unchecked CompletionException, get throws checked ExecutionException.
            try {
                CompletableFuture.supplyAsync(() -> loadQuote("XX0000000000"), io).join();
            } catch (CompletionException e) {
                System.out.println("join -> CompletionException caused by " + e.getCause().getClass().getSimpleName());
            }

            // 7. Timeouts (Java 9): orTimeout fails with TimeoutException; completeOnTimeout uses a default value.
            CompletableFuture<BigDecimal> slow = CompletableFuture.supplyAsync(() -> { sleep(1_000); return BigDecimal.TEN; }, io);
            BigDecimal stale = slow.completeOnTimeout(new BigDecimal("189.90"), 50, TimeUnit.MILLISECONDS).join();
            System.out.println("completeOnTimeout -> last known price " + stale);
            try {
                CompletableFuture.supplyAsync(() -> { sleep(1_000); return 1; }, io)
                        .orTimeout(50, TimeUnit.MILLISECONDS).join();
            } catch (CompletionException e) {
                System.out.println("orTimeout -> " + (e.getCause() instanceof TimeoutException));
            }
            // NOTE: a timeout does NOT stop the underlying task; cancel/interrupt it yourself if it matters.

            // 8. Fan-out over a map of ISINs, collecting results into a Map with streams.
            Map<String, BigDecimal> prices = List.of("US0378331005", "DE0007164600").stream()
                    .map(isin -> CompletableFuture.supplyAsync(() -> loadQuote(isin), io))
                    .toList()                                   // materialise FIRST so all tasks start in parallel
                    .stream()
                    .map(CompletableFuture::join)
                    .collect(java.util.stream.Collectors.toMap(Quote::isin, Quote::price, (a, b) -> a, java.util.TreeMap::new));
            System.out.println(prices);
            // PITFALL: .map(supplyAsync).map(join) in ONE pipeline runs sequentially, because streams are lazy
            // and process one element at a time: element 1 is joined before element 2 is even submitted.
        } // try-with-resources: ExecutorService is AutoCloseable since Java 19; close() waits for tasks.
    }
}

/* Expected output:
valuation EUR: 4158.00
parallel faster than sequential: true
fallback because: CompletionException / no quote for XX0000000000
price with fallback: 0
OK 190.00
join -> CompletionException caused by IllegalArgumentException
completeOnTimeout -> last known price 189.90
orTimeout -> true
{DE0007164600=120.50, US0378331005=190.00}
*/
