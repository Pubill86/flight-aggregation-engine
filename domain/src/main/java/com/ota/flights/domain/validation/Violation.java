package com.ota.flights.domain.validation;

import java.util.Objects;

/**
 * A single rule violation.
 *
 * @param legIndex zero-based index of the offending leg (for a connection: the leg after it),
 *                 or {@link #NO_LEG} for itinerary- or offer-level violations
 */
public record Violation(ViolationCode code, int legIndex, String message) {

    public static final int NO_LEG = -1;

    public Violation {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        if (legIndex < NO_LEG) {
            throw new IllegalArgumentException("legIndex must be >= -1");
        }
    }

    static Violation ofLeg(ViolationCode code, int legIndex, String message) {
        return new Violation(code, legIndex, message);
    }

    static Violation of(ViolationCode code, String message) {
        return new Violation(code, NO_LEG, message);
    }
}
