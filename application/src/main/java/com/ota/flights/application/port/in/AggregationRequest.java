package com.ota.flights.application.port.in;

import com.ota.flights.domain.model.AirportCode;

import java.time.LocalDate;
import java.util.Objects;

/** Route and date to query from every provider. */
public record AggregationRequest(AirportCode origin, AirportCode destination, LocalDate departureDate) {

    public AggregationRequest {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(departureDate, "departureDate");
    }
}
