package com.acme.invest.order.api;

import com.acme.invest.order.api.http.CursorCodec;
import com.acme.invest.order.api.http.ETags;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.OptionalLong;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Plain unit tests, no Spring: the cursor and ETag rules are pure functions. */
class HttpHelpersTest {

    private final CursorCodec codec = new CursorCodec("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    @Test
    void cursor_roundTrips() {
        var pos = new CursorCodec.Position(Instant.parse("2026-12-08T09:30:00.123456Z"), UUID.randomUUID());
        var token = codec.encode(pos, "ACC-1:NEW");
        assertThat(token).matches("^[A-Za-z0-9_-]+$");               // URL-safe without encoding
        assertThat(codec.decode(token, "ACC-1:NEW")).isEqualTo(pos);
    }

    @Test
    void cursor_rejectsTamperingAndFilterChange() {
        var token = codec.encode(new CursorCodec.Position(Instant.now(), UUID.randomUUID()), "ACC-1:");
        var flipped = (token.charAt(0) == 'A' ? 'B' : 'A') + token.substring(1);
        assertThatThrownBy(() -> codec.decode(flipped, "ACC-1:")).isInstanceOf(CursorCodec.InvalidCursorException.class);
        assertThatThrownBy(() -> codec.decode(token, "ACC-1:FILLED")).isInstanceOf(CursorCodec.InvalidCursorException.class);
        assertThatThrownBy(() -> codec.decode("%%%", "ACC-1:")).isInstanceOf(CursorCodec.InvalidCursorException.class);
    }

    @Test
    void ifMatch_parsing() {
        assertThat(ETags.parseIfMatch("\"7\"")).isEqualTo(OptionalLong.of(7));
        assertThat(ETags.parseIfMatch("*")).isEmpty();
        assertThatThrownBy(() -> ETags.parseIfMatch("W/\"7\"")).isInstanceOf(ETags.MalformedETagException.class);
        assertThatThrownBy(() -> ETags.parseIfMatch("\"7\", \"8\"")).isInstanceOf(ETags.MalformedETagException.class);
        assertThatThrownBy(() -> ETags.parseIfMatch("7")).isInstanceOf(ETags.MalformedETagException.class);
    }
}
