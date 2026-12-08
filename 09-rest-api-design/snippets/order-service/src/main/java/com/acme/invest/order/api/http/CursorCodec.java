package com.acme.invest.order.api.http;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

/**
 * Encodes a keyset position (createdAt, orderId) into an opaque, tamper-evident cursor string.
 * <p>
 * Opaque: clients must treat it as a token, which lets us change the sort key or the encoding later
 * without a breaking change. Tamper-evident (HMAC): a client cannot hand-craft a cursor to probe
 * other positions, and we can reject garbage with a clean 400 instead of a SQL error.
 * The filter hash binds a cursor to the query it came from: reusing it with other filters is rejected,
 * because the position would be meaningless in a differently filtered result set.
 * <p>
 * Pure JDK on purpose: no JSON library needed, trivially unit-testable.
 */
public final class CursorCodec {

    private static final String HMAC_ALG = "HmacSHA256";
    private static final int MAC_BYTES = 16;              // truncated HMAC: plenty for tamper detection
    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();  // URL-safe, no '='
    private static final Base64.Decoder DEC = Base64.getUrlDecoder();

    private final SecretKeySpec key;

    public CursorCodec(byte[] secret) {
        if (secret.length < 32) {
            throw new IllegalArgumentException("cursor secret must be at least 256 bits");
        }
        this.key = new SecretKeySpec(secret, HMAC_ALG);
    }

    public record Position(Instant createdAt, UUID orderId) {
    }

    public String encode(Position position, String filterFingerprint) {
        var payload = position.createdAt() + "|" + position.orderId() + "|" + filterFingerprint;
        var payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        var mac = mac(payloadBytes);
        var out = new byte[payloadBytes.length + MAC_BYTES];
        System.arraycopy(payloadBytes, 0, out, 0, payloadBytes.length);
        System.arraycopy(mac, 0, out, payloadBytes.length, MAC_BYTES);
        return ENC.encodeToString(out);
    }

    public Position decode(String cursor, String filterFingerprint) {
        byte[] raw;
        try {
            raw = DEC.decode(cursor);
        } catch (IllegalArgumentException e) {
            throw new InvalidCursorException("cursor is not valid base64url");
        }
        if (raw.length <= MAC_BYTES) {
            throw new InvalidCursorException("cursor is too short");
        }
        var payloadBytes = Arrays.copyOf(raw, raw.length - MAC_BYTES);
        var givenMac = Arrays.copyOfRange(raw, raw.length - MAC_BYTES, raw.length);
        var expectedMac = Arrays.copyOf(mac(payloadBytes), MAC_BYTES);
        // Constant-time comparison: do not leak how many bytes matched.
        if (!MessageDigest.isEqual(givenMac, expectedMac)) {
            throw new InvalidCursorException("cursor signature mismatch");
        }
        // Limit 3: the instant and the UUID never contain '|', the filter fingerprint might.
        var parts = new String(payloadBytes, StandardCharsets.UTF_8).split("\\|", 3);
        if (parts.length != 3) {
            throw new InvalidCursorException("cursor payload malformed");
        }
        if (!parts[2].equals(filterFingerprint)) {
            throw new InvalidCursorException("cursor was issued for a different filter; restart from the first page");
        }
        try {
            return new Position(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (DateTimeParseException | IllegalArgumentException e) {
            throw new InvalidCursorException("cursor payload malformed");
        }
    }

    private byte[] mac(byte[] data) {
        try {
            var mac = Mac.getInstance(HMAC_ALG);   // Mac is not thread-safe: one instance per call is cheap enough
            mac.init(key);
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static final class InvalidCursorException extends RuntimeException {
        public InvalidCursorException(String message) {
            super(message);
        }
    }
}
