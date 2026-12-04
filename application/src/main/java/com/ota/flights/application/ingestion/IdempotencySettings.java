package com.ota.flights.application.ingestion;

import java.time.Duration;
import java.util.Objects;

/**
 * @param reservationTtl how long an in-flight reservation blocks other consumers if its owner dies without
 *                       releasing it (must exceed the worst-case processing time of one batch)
 * @param completedTtl   how long the fast-path "already processed" answer is kept in Redis
 */
public record IdempotencySettings(Duration reservationTtl, Duration completedTtl) {

    public IdempotencySettings {
        Objects.requireNonNull(reservationTtl, "reservationTtl");
        Objects.requireNonNull(completedTtl, "completedTtl");
        if (!reservationTtl.isPositive()) {
            throw new IllegalArgumentException("reservationTtl must be positive");
        }
        if (completedTtl.compareTo(reservationTtl) < 0) {
            throw new IllegalArgumentException("completedTtl must be >= reservationTtl");
        }
    }

    public static IdempotencySettings defaults() {
        return new IdempotencySettings(Duration.ofMinutes(5), Duration.ofHours(24));
    }
}
