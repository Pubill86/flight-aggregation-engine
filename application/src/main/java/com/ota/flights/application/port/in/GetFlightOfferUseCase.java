package com.ota.flights.application.port.in;

import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;

import java.util.Optional;

public interface GetFlightOfferUseCase {

    Optional<FlightOffer> get(FlightOfferId id);
}
