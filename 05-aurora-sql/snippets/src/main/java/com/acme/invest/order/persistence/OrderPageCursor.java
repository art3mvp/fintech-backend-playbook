package com.acme.invest.order.persistence;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque keyset cursor returned to API clients as "nextCursor". Opaque (base64) so clients
 * cannot build or depend on it, and we can change its content later without breaking them.
 */
public record OrderPageCursor(Instant createdAt, UUID orderId) {

    public String encode() {
        var raw = createdAt.toString() + "|" + orderId;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static OrderPageCursor decode(String cursor) {
        var raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        var parts = raw.split("\\|", 2);
        if (parts.length != 2) throw new IllegalArgumentException("Malformed cursor");
        return new OrderPageCursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
    }
}
