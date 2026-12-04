package com.ota.flights.application.port.in;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Raw search request as received from a driving adapter (REST). Every field is optional;
 * the use case validates and normalizes it into a domain {@code SearchCriteria}.
 *
 * @param currency currency of {@code maxPrice}; must be the selling currency when given (ADR-0003 §8)
 * @param sort     {@code PRICE_ASC} (default) or {@code PRICE_DESC}
 * @param cursor   opaque token from a previous page's {@code nextCursor}
 */
public record SearchFlightsQuery(
        String origin,
        String destination,
        LocalDate departureDate,
        BigDecimal maxPrice,
        String currency,
        String carrier,
        String sort,
        Integer pageSize,
        String cursor) {

    public static SearchFlightsQuery route(String origin, String destination, LocalDate date) {
        return new SearchFlightsQuery(origin, destination, date, null, null, null, null, null, null);
    }

    public SearchFlightsQuery withCursor(String next) {
        return new SearchFlightsQuery(origin, destination, departureDate, maxPrice, currency, carrier, sort, pageSize, next);
    }

    public SearchFlightsQuery withPageSize(Integer size) {
        return new SearchFlightsQuery(origin, destination, departureDate, maxPrice, currency, carrier, sort, size, cursor);
    }
}
