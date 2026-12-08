package com.acme.invest.order.persistence;

import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Turns DynamoDB's LastEvaluatedKey into an opaque, tamper-proof API cursor and back.
 *
 * Why not return LastEvaluatedKey as-is?
 *  - it leaks the key design (PK/SK/GSI names) into the public API contract;
 *  - a client could edit it to start reading in another customer's partition key range.
 * So the cursor is HMAC-signed, and on decode we also check that it belongs to the partition the
 * caller is allowed to read (expectedAttribute == expectedValue).
 *
 * All key attributes of acme-trading are strings (S), which keeps the encoding trivial.
 */
public final class PageCursor {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private final byte[] hmacKey;

    public PageCursor(byte[] hmacKey) {
        if (hmacKey.length < 32) {
            throw new IllegalArgumentException("use at least a 256-bit key");
        }
        this.hmacKey = hmacKey.clone();
    }

    public String encode(Map<String, AttributeValue> lastEvaluatedKey) {
        if (lastEvaluatedKey == null || lastEvaluatedKey.isEmpty()) {
            return null; // no more pages
        }
        // TreeMap -> deterministic order, so the signature is stable
        String payload = new TreeMap<>(lastEvaluatedKey).entrySet().stream()
                .map(e -> b64(e.getKey()) + ":" + b64(requireString(e.getValue())))
                .collect(Collectors.joining(","));
        return b64(payload) + "." + B64.encodeToString(sign(payload));
    }

    public Map<String, AttributeValue> decode(String cursor, String expectedAttribute, String expectedValue) {
        if (cursor == null || cursor.isBlank()) {
            return null; // first page: exclusiveStartKey(null) is allowed by the SDK builders
        }
        String[] parts = cursor.split("\\.");
        if (parts.length != 2) {
            throw new InvalidCursorException("malformed cursor");
        }
        String payload = new String(B64D.decode(parts[0]), StandardCharsets.UTF_8);
        // constant-time comparison to avoid leaking signature bytes through timing
        if (!MessageDigest.isEqual(sign(payload), B64D.decode(parts[1]))) {
            throw new InvalidCursorException("cursor signature mismatch");
        }
        Map<String, AttributeValue> key = new LinkedHashMap<>();
        Arrays.stream(payload.split(",")).forEach(pair -> {
            String[] kv = pair.split(":");
            key.put(unb64(kv[0]), AttributeValue.fromS(unb64(kv[1])));
        });
        AttributeValue scoped = key.get(expectedAttribute);
        if (scoped == null || !expectedValue.equals(scoped.s())) {
            throw new InvalidCursorException("cursor does not belong to this resource");
        }
        return key;
    }

    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String requireString(AttributeValue v) {
        if (v.s() == null) {
            throw new IllegalArgumentException("only string key attributes are supported: " + v);
        }
        return v.s();
    }

    private static String b64(String s) {
        return B64.encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String unb64(String s) {
        return new String(B64D.decode(s), StandardCharsets.UTF_8);
    }

    public static final class InvalidCursorException extends RuntimeException {
        public InvalidCursorException(String message) {
            super(message);
        }
    }
}
