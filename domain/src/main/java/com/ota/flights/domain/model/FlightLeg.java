package com.ota.flights.domain.model;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Objects;

/**
 * One flight segment. Times carry the local offset given by the provider; identity uses the instant.
 * Only structural completeness is enforced here: business plausibility (positive duration, distinct
 * airports, ...) is the job of {@code ItineraryValidator}, so bad provider data can be reported
 * with a reason instead of crashing (ADR-0006).
 */
public record FlightLeg(
        AirlineCode carrier,
        FlightNumber flightNumber,
        AirportCode origin,
        AirportCode destination,
        OffsetDateTime departure,
        OffsetDateTime arrival) {

    public FlightLeg {
        Objects.requireNonNull(carrier, "carrier");
        Objects.requireNonNull(flightNumber, "flightNumber");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(departure, "departure");
        Objects.requireNonNull(arrival, "arrival");
    }

    public Duration duration() {
        return Duration.between(departure, arrival);
    }

    /** Marketing designator, e.g. {@code IB3001}. */
    public String designator() {
        return carrier.value() + flightNumber.value();
    }
}
