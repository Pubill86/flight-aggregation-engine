package com.ota.flights.application.ingestion;

import java.time.Duration;
import java.util.Objects;

/**
 * @param maxAge a quote not confirmed by its provider for longer than this is expired, and a batch older than
 *               this is {@code STALE} (ADR-0005 rev 3, issues 1-2)
 */
public record QuoteFreshness(Duration maxAge) {

    public QuoteFreshness {
        Objects.requireNonNull(maxAge, "maxAge");
        if (!maxAge.isPositive()) {
            throw new IllegalArgumentException("maxAge must be positive");
        }
    }

    public static QuoteFreshness defaults() {
        return new QuoteFreshness(Duration.ofHours(6));
    }
}
