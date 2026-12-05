package com.ota.flights.application.port.in;

import com.ota.flights.domain.model.AirportCode;

import java.util.List;

/** The airports that aggregation and search accept as origin or destination. */
public interface ListAirportsUseCase {

    /** Returns the supported airports, sorted; empty when any well-formed code is accepted. */
    List<AirportCode> airports();
}
