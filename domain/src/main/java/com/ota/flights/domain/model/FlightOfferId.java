package com.ota.flights.domain.model;

import java.util.Objects;
import java.util.UUID;

/** Stable identity of an aggregated offer; also the keyset tie-breaker (ADR-0004). */
public record FlightOfferId(UUID value) implements Comparable<FlightOfferId> {

    public FlightOfferId {
        Objects.requireNonNull(value, "value");
    }

    public static FlightOfferId parse(String text) {
        return new FlightOfferId(UUID.fromString(text));
    }

    /** Lexical order of the canonical string, so it matches PostgreSQL's ordering of uuid columns. */
    @Override
    public int compareTo(FlightOfferId other) {
        return value.toString().compareTo(other.value.toString());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
