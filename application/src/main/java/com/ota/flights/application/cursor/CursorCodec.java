package com.ota.flights.application.cursor;

import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.search.SearchCursor;
import com.ota.flights.domain.search.SortOrder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Objects;

/**
 * Opaque keyset cursor: {@code base64url(v1|sort|lastPrice|lastId|filterHash) "." base64url(HMAC-SHA256)}.
 * The HMAC prevents clients from forging positions; the filter hash prevents reusing a cursor with other
 * filters (ADR-0004, ADR-0007). Thread-safe.
 */
public final class CursorCodec {

    private static final String VERSION = "v1";
    private static final String ALGORITHM = "HmacSHA256";
    private static final int MAX_TOKEN_LENGTH = 512;
    private static final int MIN_SECRET_BYTES = 32;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final SecretKeySpec key;

    public CursorCodec(byte[] secret) {
        Objects.requireNonNull(secret, "secret");
        if (secret.length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException("cursor secret must have at least " + MIN_SECRET_BYTES + " bytes");
        }
        this.key = new SecretKeySpec(secret.clone(), ALGORITHM);
    }

    public String encode(SearchCursor cursor, String filterHash) {
        Objects.requireNonNull(cursor, "cursor");
        Objects.requireNonNull(filterHash, "filterHash");
        String payload = String.join("|", VERSION, cursor.sort().name(), cursor.lastPrice().toPlainString(),
                cursor.lastId().toString(), filterHash);
        return sign(payload);
    }

    /**
     * @throws InvalidCursorException if the token is malformed, forged, of another version, or was issued for
     *                                another sort order or other filters
     */
    public SearchCursor decode(String token, SortOrder expectedSort, String expectedFilterHash) {
        if (token == null || token.isEmpty() || token.length() > MAX_TOKEN_LENGTH) {
            throw new InvalidCursorException("cursor is empty or too long");
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1 || token.indexOf('.', dot + 1) >= 0) {
            throw new InvalidCursorException("cursor is malformed");
        }
        byte[] payloadBytes;
        byte[] signature;
        try {
            payloadBytes = DECODER.decode(token.substring(0, dot));
            signature = DECODER.decode(token.substring(dot + 1));
        } catch (IllegalArgumentException e) {
            throw new InvalidCursorException("cursor is not valid base64url");
        }
        if (!MessageDigest.isEqual(mac(payloadBytes), signature)) {
            throw new InvalidCursorException("cursor signature is invalid");
        }
        return parse(new String(payloadBytes, StandardCharsets.UTF_8), expectedSort, expectedFilterHash);
    }

    private static SearchCursor parse(String payload, SortOrder expectedSort, String expectedFilterHash) {
        String[] parts = payload.split("\\|", -1);
        if (parts.length != 5 || !VERSION.equals(parts[0])) {
            throw new InvalidCursorException("cursor version is not supported");
        }
        if (!expectedSort.name().equals(parts[1])) {
            throw new InvalidCursorException("cursor was issued for another sort order");
        }
        if (!expectedFilterHash.equals(parts[4])) {
            throw new InvalidCursorException("cursor was issued for other filters");
        }
        try {
            return new SearchCursor(expectedSort, new BigDecimal(parts[2]), FlightOfferId.parse(parts[3]));
        } catch (IllegalArgumentException e) { // NumberFormatException is an IllegalArgumentException
            throw new InvalidCursorException("cursor position is invalid");
        }
    }

    /** Signs an arbitrary payload; package-private so tests can build signed-but-invalid tokens. */
    String sign(String payload) {
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        return ENCODER.encodeToString(bytes) + "." + ENCODER.encodeToString(mac(bytes));
    }

    private byte[] mac(byte[] payload) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return mac.doFinal(payload);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is mandatory on every Java platform", e);
        }
    }
}
