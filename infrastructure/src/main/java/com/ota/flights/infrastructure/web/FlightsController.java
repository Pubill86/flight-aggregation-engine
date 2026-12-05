package com.ota.flights.infrastructure.web;

import com.ota.flights.application.port.in.GetFlightOfferUseCase;
import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.application.port.in.SearchFlightsQuery;
import com.ota.flights.application.port.in.SearchFlightsUseCase;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.infrastructure.web.ApiModel.FlightOfferDto;
import com.ota.flights.infrastructure.web.ApiModel.SearchPageDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Flight search, offer lookup and the live offer-change stream (ADR-0008). */
@RestController
@RequestMapping("/api/v1/flights")
@Tag(name = "Flights")
public class FlightsController {

    private final SearchFlightsUseCase search;
    private final GetFlightOfferUseCase offers;
    private final OfferChangeBroadcaster changes;

    public FlightsController(SearchFlightsUseCase search, GetFlightOfferUseCase offers, OfferChangeBroadcaster changes) {
        this.search = Objects.requireNonNull(search, "search");
        this.offers = Objects.requireNonNull(offers, "offers");
        this.changes = Objects.requireNonNull(changes, "changes");
    }

    @GetMapping("/search")
    @Operation(summary = "Search priced offers, cheapest first, with keyset pagination")
    public SearchPageDto search(@RequestParam(required = false) String origin,
                                @RequestParam(required = false) String destination,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                                LocalDate departureDate,
                                @RequestParam(required = false) BigDecimal maxPrice,
                                @RequestParam(required = false) String currency,
                                @RequestParam(required = false) String carrier,
                                @RequestParam(required = false) String sort,
                                @RequestParam(required = false) Integer pageSize,
                                @RequestParam(required = false) String cursor) {
        return SearchPageDto.of(search.search(new SearchFlightsQuery(origin, destination, departureDate, maxPrice,
                currency, carrier, sort, pageSize, cursor)));
    }

    @GetMapping("/{offerId}")
    @Operation(summary = "One offer by id (the spec's itineraryId, ADR-0008)")
    public FlightOfferDto offer(@PathVariable String offerId) {
        FlightOfferId id = new FlightOfferId(uuid("offerId", offerId));
        return offers.get(id).map(FlightOfferDto::of)
                .orElseThrow(() -> new ApiExceptionHandler.NotFoundException("no offer " + id));
    }

    @GetMapping(path = "/changes", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Live offer changes (SSE event offer-change), optionally for one route")
    public ResponseEntity<SseEmitter> changes(@RequestParam(required = false) String origin,
                                              @RequestParam(required = false) String destination,
                                              @RequestParam(required = false)
                                              @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate departureDate) {
        return SseResponses.of(changes.subscribe(OfferChangeBroadcaster.Filter.parse(origin, destination, departureDate)));
    }

    static UUID uuid(String field, String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            throw new InvalidRequestException(Map.of(field, "must be a UUID"));
        }
    }
}
