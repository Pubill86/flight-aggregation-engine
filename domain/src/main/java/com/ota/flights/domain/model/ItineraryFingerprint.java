package com.ota.flights.domain.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic identity of a journey, independent of provider and price (ADR-0002).
 * SHA-256 over the versioned canonical form; 64 lower-case hex characters.
 */
public record ItineraryFingerprint(String value) {

    static final String VERSION = "v1";
    private static final Pattern HEX_64 = Pattern.compile("[0-9a-f]{64}");

    public ItineraryFingerprint {
        Objects.requireNonNull(value, "fingerprint");
        if (!HEX_64.matcher(value).matches()) {
            throw new IllegalArgumentException("Fingerprint must be 64 lower-case hex chars");
        }
    }

    public static ItineraryFingerprint of(Itinerary itinerary) {
        Objects.requireNonNull(itinerary, "itinerary");
        return new ItineraryFingerprint(sha256Hex(canonicalForm(itinerary)));
    }

    /**
     * {@code v1|IB|123|MAD|BCN|2027-01-15T09:15:00Z;BA|117|...}. Codes are already normalized by their
     * value objects; departure is converted to a UTC instant truncated to the minute (schedules are
     * minute-precise, so stray seconds from a feed must not split a group); arrival is excluded.
     */
    public static String canonicalForm(Itinerary itinerary) {
        return itinerary.legs().stream()
                .map(leg -> String.join("|",
                        leg.carrier().value(),
                        leg.flightNumber().value(),
                        leg.origin().value(),
                        leg.destination().value(),
                        leg.departure().toInstant().truncatedTo(ChronoUnit.MINUTES).toString()))
                .collect(Collectors.joining(";", VERSION + "|", ""));
    }

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory on every Java platform", e);
        }
    }

    private static String sha256Hex(String text) {
        return HexFormat.of().formatHex(sha256(text));
    }

    @Override
    public String toString() {
        return value;
    }
}
