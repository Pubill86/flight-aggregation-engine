package com.ota.flights.domain.search;

import com.ota.flights.domain.model.FlightOffer;

import java.util.Comparator;

/**
 * Supported orderings. Each is a total order: final price, then offer id as tie-breaker, both in the
 * same direction, so SQL can use a row-value comparison {@code (final_price, id) > (?, ?)} (ADR-0004).
 */
public enum SortOrder {
    PRICE_ASC,
    PRICE_DESC;

    private static final Comparator<FlightOffer> ASC = Comparator
            .comparing((FlightOffer o) -> o.finalPrice().amount())
            .thenComparing(FlightOffer::id);

    public Comparator<FlightOffer> comparator() {
        return this == PRICE_ASC ? ASC : ASC.reversed();
    }

    public boolean ascending() {
        return this == PRICE_ASC;
    }
}
