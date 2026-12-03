package com.ota.flights.domain.search;

import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Keyset position: the sort values of the last row of the previous page (ADR-0004).
 * Encoding/signing for transport is an application concern; this is the domain meaning.
 */
public record SearchCursor(SortOrder sort, BigDecimal lastPrice, FlightOfferId lastId) {

    public SearchCursor {
        Objects.requireNonNull(sort, "sort");
        Objects.requireNonNull(lastPrice, "lastPrice");
        Objects.requireNonNull(lastId, "lastId");
        if (lastPrice.signum() < 0) {
            throw new IllegalArgumentException("lastPrice must not be negative");
        }
    }

    public static SearchCursor after(FlightOffer last, SortOrder sort) {
        return new SearchCursor(sort, last.finalPrice().amount(), last.id());
    }

    /** True if {@code offer} comes strictly after this cursor in the cursor's sort order. */
    public boolean admits(FlightOffer offer) {
        int cmp = offer.finalPrice().amount().compareTo(lastPrice);
        if (cmp == 0) {
            cmp = offer.id().compareTo(lastId);
        }
        return sort.ascending() ? cmp > 0 : cmp < 0;
    }
}
