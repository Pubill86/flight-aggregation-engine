package com.ota.flights.infrastructure.web;

import com.ota.flights.application.port.in.ListCarriersUseCase;
import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.infrastructure.web.ApiModel.CarriersDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/** The carriers accepted as the search filter (ADR-0008); clients use it to check codes before a request. */
@RestController
@Tag(name = "Flights")
public class CarriersController {

    private final ListCarriersUseCase carriers;

    public CarriersController(ListCarriersUseCase carriers) {
        this.carriers = Objects.requireNonNull(carriers, "carriers");
    }

    @GetMapping("/api/v1/carriers")
    @Operation(summary = "Supported carrier codes, sorted; empty when any IATA airline code is accepted")
    public CarriersDto carriers() {
        return new CarriersDto(carriers.carriers().stream().map(AirlineCode::value).toList());
    }
}
