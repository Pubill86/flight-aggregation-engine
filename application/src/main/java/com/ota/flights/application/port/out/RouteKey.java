package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.FlightOffer;

import java.time.LocalDate;
import java.util.Objects;

/** A searchable route on a local date: the unit of cache invalidation. */
public record RouteKey(AirportCode origin, AirportCode destination, LocalDate departureDate) {

    public RouteKey {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(departureDate, "departureDate");
    }

    public static RouteKey of(FlightOffer offer) {
        var itinerary = offer.itinerary();
        return new RouteKey(itinerary.origin(), itinerary.destination(), itinerary.departureDate());
    }
}
