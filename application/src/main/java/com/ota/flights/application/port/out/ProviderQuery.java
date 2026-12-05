package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.AirportCode;

import java.time.LocalDate;
import java.util.Objects;

/** What every provider is asked: one route on one local departure date. */
public record ProviderQuery(AirportCode origin, AirportCode destination, LocalDate departureDate) {

    public ProviderQuery {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(departureDate, "departureDate");
    }
}
