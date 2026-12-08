package com.acme.invest.order.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Cursor-paginated collection. Wrapping the array in an object (instead of returning a bare JSON array)
 * leaves room to add fields later without breaking clients, and avoids old JSON-array hijacking issues.
 */
public record OrderPageResponse(List<OrderResponse> items, Page page) {

    /**
     * @param nextCursor opaque token; absent on the last page. Clients must not parse or build it.
     * @param next       convenience link with the same filters + cursor already applied
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Page(int limit, boolean hasMore, String nextCursor, String next) {
    }
}
