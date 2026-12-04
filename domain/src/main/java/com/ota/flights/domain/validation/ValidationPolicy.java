package com.ota.flights.domain.validation;

import java.time.Duration;
import java.util.Objects;

/**
 * Business-tunable validation thresholds (ADR-0006). Supplied from configuration by the
 * infrastructure layer; {@link #defaults()} documents the initial values.
 *
 * @param minConnectionTime minimum ground time between connecting legs (inclusive)
 * @param maxLayover        maximum ground time between connecting legs (inclusive)
 * @param maxLegDuration    longest plausible single leg (inclusive)
 * @param maxLegs           maximum number of legs in one itinerary
 */
public record ValidationPolicy(Duration minConnectionTime, Duration maxLayover, Duration maxLegDuration, int maxLegs) {

    public ValidationPolicy {
        Objects.requireNonNull(minConnectionTime, "minConnectionTime");
        Objects.requireNonNull(maxLayover, "maxLayover");
        Objects.requireNonNull(maxLegDuration, "maxLegDuration");
        if (minConnectionTime.isNegative()) {
            throw new IllegalArgumentException("minConnectionTime must not be negative");
        }
        if (maxLayover.compareTo(minConnectionTime) < 0) {
            throw new IllegalArgumentException("maxLayover must be >= minConnectionTime");
        }
        if (!maxLegDuration.isPositive()) {
            throw new IllegalArgumentException("maxLegDuration must be positive");
        }
        if (maxLegs < 1) {
            throw new IllegalArgumentException("maxLegs must be >= 1");
        }
    }

    public static ValidationPolicy defaults() {
        return new ValidationPolicy(Duration.ofMinutes(45), Duration.ofHours(24), Duration.ofHours(20), 4);
    }
}
