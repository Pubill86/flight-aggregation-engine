package com.ota.flights.domain.validation;

/** Reasons an offer is rejected (ADR-0006). Stable names: used as metric tags and in the DLQ. */
public enum ViolationCode {
    // leg level ("dead legs")
    SAME_ORIGIN_DESTINATION,
    NON_POSITIVE_DURATION,
    IMPLAUSIBLE_DURATION,
    // itinerary level
    BROKEN_CONNECTION,
    CONNECTION_TOO_SHORT,
    LAYOVER_TOO_LONG,
    CIRCULAR_ROUTE,
    TOO_MANY_LEGS,
    // offer level
    DEPARTED,
    INVALID_PRICE,
    UNSUPPORTED_CURRENCY
}
