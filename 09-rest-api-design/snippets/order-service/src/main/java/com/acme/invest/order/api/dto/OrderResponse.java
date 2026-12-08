package com.acme.invest.order.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * Public representation of an order. Field names are part of the contract: renaming one is a breaking change.
 * Instants are serialized as ISO 8601 UTC strings ("2026-12-08T10:15:30.123Z"); Spring Boot disables
 * WRITE_DATES_AS_TIMESTAMPS by default, so no extra Jackson config is needed.
 * <p>
 * status is a String, not an enum, in the public contract documentation: clients must tolerate values
 * they do not know yet (see "backward compatibility" in the README).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrderResponse(
        String orderId,
        String accountId,
        String isin,
        String side,
        String type,
        String quantity,
        MoneyDto limitPrice,
        String status,
        Instant createdAt,
        Links _links) {

    /** Minimal, pragmatic hypermedia: links clients may follow, not a full HATEOAS engine. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Links(Link self, Link cancel) {
    }

    public record Link(String href, String method) {
    }
}
