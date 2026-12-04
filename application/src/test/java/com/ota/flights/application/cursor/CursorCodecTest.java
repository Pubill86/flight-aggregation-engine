package com.ota.flights.application.cursor;

import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.search.SearchCursor;
import com.ota.flights.domain.search.SortOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static com.ota.flights.application.Fixtures.SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("CursorCodec: opaque, signed, filter-bound keyset cursors (ADR-0004, ADR-0007)")
class CursorCodecTest {

    private static final String HASH = "0123456789abcdef";
    private final CursorCodec codec = new CursorCodec(SECRET);
    private final SearchCursor cursor = new SearchCursor(SortOrder.PRICE_ASC, new BigDecimal("105.00"),
            FlightOfferId.parse("0b5e2c4a-9f1d-8e3c-a7b6-1234567890ab"));

    @Test
    @DisplayName("round-trips sort, last price (with scale) and last id")
    void roundTrip() {
        String token = codec.encode(cursor, HASH);
        SearchCursor decoded = codec.decode(token, SortOrder.PRICE_ASC, HASH);
        assertThat(decoded).isEqualTo(cursor);
        assertThat(decoded.lastPrice().toPlainString()).isEqualTo("105.00");
    }

    @Test
    @DisplayName("is URL-safe and opaque (no raw price or id visible)")
    void opaque() {
        String token = codec.encode(cursor, HASH);
        assertThat(token).matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+").doesNotContain("105.00");
    }

    @Test
    @DisplayName("is deterministic: the same position gives the same token (cacheable)")
    void deterministic() {
        assertThat(codec.encode(cursor, HASH)).isEqualTo(codec.encode(cursor, HASH));
    }

    @Test
    @DisplayName("rejects a token whose payload was modified (e.g. a lower price to skip ahead)")
    void tamperedPayload() {
        String token = codec.encode(cursor, HASH);
        String forged = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("v1|PRICE_ASC|1.00|0b5e2c4a-9f1d-8e3c-a7b6-1234567890ab|" + HASH).getBytes(StandardCharsets.UTF_8))
                + token.substring(token.indexOf('.'));
        assertThatThrownBy(() -> codec.decode(forged, SortOrder.PRICE_ASC, HASH))
                .isInstanceOf(InvalidCursorException.class).hasMessageContaining("signature");
    }

    @Test
    @DisplayName("rejects a token whose signature was modified")
    void tamperedSignature() {
        String token = codec.encode(cursor, HASH);
        char last = token.charAt(token.length() - 1);
        String forged = token.substring(0, token.length() - 1) + (last == 'A' ? 'B' : 'A');
        assertThatThrownBy(() -> codec.decode(forged, SortOrder.PRICE_ASC, HASH)).isInstanceOf(InvalidCursorException.class);
    }

    @Test
    @DisplayName("rejects a token signed with another secret")
    void otherSecret() {
        String token = new CursorCodec("another-secret-0123456789-abcdefghij".getBytes()).encode(cursor, HASH);
        assertThatThrownBy(() -> codec.decode(token, SortOrder.PRICE_ASC, HASH)).isInstanceOf(InvalidCursorException.class);
    }

    @Test
    @DisplayName("rejects a cursor reused with different filters")
    void otherFilters() {
        String token = codec.encode(cursor, HASH);
        assertThatThrownBy(() -> codec.decode(token, SortOrder.PRICE_ASC, "fedcba9876543210"))
                .isInstanceOf(InvalidCursorException.class).hasMessageContaining("filters");
    }

    @Test
    @DisplayName("rejects a cursor reused with another sort order")
    void otherSort() {
        String token = codec.encode(cursor, HASH);
        assertThatThrownBy(() -> codec.decode(token, SortOrder.PRICE_DESC, HASH))
                .isInstanceOf(InvalidCursorException.class).hasMessageContaining("sort");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"garbage", "a.b.c", ".", "abc.", ".abc", "!!!.###"})
    @DisplayName("rejects malformed tokens without leaking exceptions")
    void malformed(String token) {
        assertThatThrownBy(() -> codec.decode(token, SortOrder.PRICE_ASC, HASH)).isInstanceOf(InvalidCursorException.class);
    }

    @Test
    @DisplayName("rejects oversized tokens before doing any crypto work")
    void oversized() {
        assertThatThrownBy(() -> codec.decode("a".repeat(600) + ".b", SortOrder.PRICE_ASC, HASH))
                .isInstanceOf(InvalidCursorException.class);
    }

    @Test
    @DisplayName("a correctly signed token with an unknown version or bad fields is rejected")
    void signedButInvalidPayload() {
        assertThatThrownBy(() -> codec.decode(codec.sign("v9|PRICE_ASC|1|0b5e2c4a-9f1d-8e3c-a7b6-1234567890ab|" + HASH),
                SortOrder.PRICE_ASC, HASH)).isInstanceOf(InvalidCursorException.class).hasMessageContaining("version");
        assertThatThrownBy(() -> codec.decode(codec.sign("v1|PRICE_ASC|-5|0b5e2c4a-9f1d-8e3c-a7b6-1234567890ab|" + HASH),
                SortOrder.PRICE_ASC, HASH)).isInstanceOf(InvalidCursorException.class);
        assertThatThrownBy(() -> codec.decode(codec.sign("v1|PRICE_ASC|1|not-a-uuid|" + HASH),
                SortOrder.PRICE_ASC, HASH)).isInstanceOf(InvalidCursorException.class);
    }

    @Test
    @DisplayName("requires a secret of at least 32 bytes")
    void shortSecret() {
        assertThatThrownBy(() -> new CursorCodec("short".getBytes())).isInstanceOf(IllegalArgumentException.class);
    }
}
