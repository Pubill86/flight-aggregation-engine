package com.ota.flights.infrastructure.web;

import com.ota.flights.application.port.in.ListAirportsUseCase;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.infrastructure.web.ApiModel.AirportsDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/** The airports accepted as origin or destination (ADR-0008); clients use it to check codes before a request. */
@RestController
@Tag(name = "Flights")
public class AirportsController {

    private final ListAirportsUseCase airports;

    public AirportsController(ListAirportsUseCase airports) {
        this.airports = Objects.requireNonNull(airports, "airports");
    }

    @GetMapping("/api/v1/airports")
    @Operation(summary = "Supported airport codes, sorted; empty when any IATA code is accepted")
    public AirportsDto airports() {
        return new AirportsDto(airports.airports().stream().map(AirportCode::value).toList());
    }
}
