package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.Itinerary;
import com.ota.flights.domain.model.ProviderOffer;

import java.time.LocalDate;
import java.util.Objects;

/**
 * A searchable route on a local date (the local date of the first departure, ADR-0002): the unit of cache
 * invalidation, of provider snapshots (ADR-0005 rev 3) and the {@code flight.raw} message key.
 */
public record RouteKey(AirportCode origin, AirportCode destination, LocalDate departureDate) {

    public RouteKey {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(departureDate, "departureDate");
    }

    public static RouteKey of(FlightOffer offer) {
        return of(offer.itinerary());
    }

    public static RouteKey of(ProviderOffer offer) {
        return of(offer.itinerary());
    }

    public static RouteKey of(Itinerary itinerary) {
        return new RouteKey(itinerary.origin(), itinerary.destination(), itinerary.departureDate());
    }

    /** Stable textual form, e.g. {@code MAD-JFK-2027-01-15}: Kafka key and storage key. */
    public String asKey() {
        return origin.value() + '-' + destination.value() + '-' + departureDate;
    }
}
