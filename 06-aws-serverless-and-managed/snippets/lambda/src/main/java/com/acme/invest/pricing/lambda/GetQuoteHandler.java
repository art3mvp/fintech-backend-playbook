package com.acme.invest.pricing.lambda;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import org.crac.Core;
import org.crac.Resource;

import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;

/**
 * pricing-service: GET /quotes/{isin} behind an API Gateway HTTP API (payload format 2.0).
 *
 * Plain handler, no Spring: this endpoint is a single read, so a framework would only add cold-start time.
 * SnapStart is enabled on the function; the CRaC beforeCheckpoint hook "primes" the code paths
 * (Jackson, SDK marshalling) so that work is captured in the snapshot instead of paid on the first request.
 */
public class GetQuoteHandler implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse>, Resource {

    private static final Pattern ISIN = Pattern.compile("^[A-Z]{2}[A-Z0-9]{9}[0-9]$");
    private static final Map<String, String> JSON = Map.of(
            "Content-Type", "application/json",
            "Cache-Control", "max-age=1"); // quotes are short-lived; lets CloudFront absorb bursts

    public record Money(BigDecimal amount, Currency currency) {}
    public record Quote(String isin, Money bid, Money ask, Instant asOf) {}
    record Problem(String title, int status, String detail) {}

    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    // Created once per execution environment and reused across invocations (connection pooling, credentials).
    private final DynamoDbClient dynamo = DynamoDbClient.builder()
            .httpClient(UrlConnectionHttpClient.create())
            .build();
    private final String table = System.getenv("QUOTES_TABLE");

    public GetQuoteHandler() {
        Core.getGlobalContext().register(this); // no-op without SnapStart/CRaC
    }

    @Override
    public APIGatewayV2HTTPResponse handleRequest(APIGatewayV2HTTPEvent event, Context context) {
        String isin = Optional.ofNullable(event.getPathParameters())
                .map(p -> p.get("isin"))
                .map(String::toUpperCase)
                .orElse("");
        if (!ISIN.matcher(isin).matches()) {
            return problem(400, "Invalid ISIN", "Path parameter must be a 12-character ISIN");
        }
        return findQuote(isin)
                .map(q -> respond(200, q))
                .orElseGet(() -> problem(404, "Quote not found", "No quote for " + isin));
    }

    Optional<Quote> findQuote(String isin) {
        var item = dynamo.getItem(GetItemRequest.builder()
                .tableName(table)
                .key(Map.of("pk", AttributeValue.fromS("QUOTE#" + isin), "sk", AttributeValue.fromS("LATEST")))
                .build()).item();
        if (item == null || item.isEmpty()) {
            return Optional.empty();
        }
        var ccy = Currency.getInstance(item.get("currency").s());
        return Optional.of(new Quote(
                isin,
                new Money(new BigDecimal(item.get("bid").n()), ccy), // DynamoDB N -> BigDecimal, no double
                new Money(new BigDecimal(item.get("ask").n()), ccy),
                Instant.parse(item.get("asOf").s())));
    }

    private APIGatewayV2HTTPResponse respond(int status, Object body) {
        try {
            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(status)
                    .withHeaders(JSON)
                    .withBody(mapper.writeValueAsString(body))
                    .build();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("serialization failed", e); // API Gateway turns this into a 500
        }
    }

    private APIGatewayV2HTTPResponse problem(int status, String title, String detail) {
        var response = respond(status, new Problem(title, status, detail));
        response.setHeaders(Map.of("Content-Type", "application/problem+json"));
        return response;
    }

    // ---- SnapStart runtime hooks ----

    @Override
    public void beforeCheckpoint(org.crac.Context<? extends Resource> context) {
        // Exercise serialization and the SDK request path once so classes are loaded and JIT-warm in the snapshot.
        // A missing item is fine; we only care about touching the code. Do NOT cache credentials-derived
        // or unique values here: every restored environment would share them.
        try {
            mapper.writeValueAsString(new Quote("XX0000000000",
                    new Money(BigDecimal.ONE, Currency.getInstance("EUR")),
                    new Money(BigDecimal.ONE, Currency.getInstance("EUR")), Instant.EPOCH));
            findQuote("XX0000000000");
        } catch (Exception ignored) {
            // priming is best-effort
        }
    }

    @Override
    public void afterRestore(org.crac.Context<? extends Resource> context) {
        // Place to re-seed randomness or refresh anything time-sensitive captured before the snapshot.
    }
}
