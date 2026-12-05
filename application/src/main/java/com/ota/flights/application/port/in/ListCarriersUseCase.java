package com.ota.flights.application.port.in;

import com.ota.flights.domain.model.AirlineCode;

import java.util.List;

/** The carriers that search accepts as a filter. */
public interface ListCarriersUseCase {

    /** Returns the supported carriers, sorted; empty when any well-formed code is accepted. */
    List<AirlineCode> carriers();
}
