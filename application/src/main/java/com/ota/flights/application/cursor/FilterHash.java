package com.ota.flights.application.cursor;

import com.ota.flights.domain.search.SearchCriteria;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Short digest of the normalized filters and sort (not the page size or cursor), used to bind a cursor
 * to the query that issued it and as part of the cache key (ADR-0007).
 */
public final class FilterHash {

    private FilterHash() {
    }

    public static String of(SearchCriteria c) {
        String canonical = String.join("|",
                "o=" + (c.origin() == null ? "" : c.origin().value()),
                "d=" + (c.destination() == null ? "" : c.destination().value()),
                "dt=" + (c.departureDate() == null ? "" : c.departureDate()),
                "max=" + (c.maxPrice() == null ? "" : c.maxPrice().amount().stripTrailingZeros().toPlainString()
                        + c.maxPrice().currency().getCurrencyCode()),
                "c=" + (c.carrier() == null ? "" : c.carrier().value()),
                "s=" + c.sort().name());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory on every Java platform", e);
        }
    }
}
