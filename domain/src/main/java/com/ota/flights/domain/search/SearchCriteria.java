package com.ota.flights.domain.search;

import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.Money;

import java.time.LocalDate;
import java.util.Objects;

/**
 * Search filters and page request. Every filter is optional ({@code null} = no constraint).
 * {@link #matches(FlightOffer)} is the reference semantics the persistence query must reproduce.
 *
 * @param maxPrice inclusive upper bound on the final (marked-up) price, in the selling currency
 * @param carrier  matches itineraries where any leg is operated by this carrier
 * @param cursor   keyset position, or {@code null} for the first page
 */
public record SearchCriteria(
        AirportCode origin,
        AirportCode destination,
        LocalDate departureDate,
        Money maxPrice,
        AirlineCode carrier,
        SortOrder sort,
        int pageSize,
        SearchCursor cursor) {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    public SearchCriteria {
        Objects.requireNonNull(sort, "sort");
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("pageSize must be within 1.." + MAX_PAGE_SIZE + ": " + pageSize);
        }
        if (origin != null && origin.equals(destination)) {
            throw new IllegalArgumentException("origin and destination must differ");
        }
        if (maxPrice != null && maxPrice.isZero()) {
            throw new IllegalArgumentException("maxPrice must be positive");
        }
        if (cursor != null && cursor.sort() != sort) {
            throw new IllegalArgumentException("cursor was issued for " + cursor.sort() + ", not " + sort);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public boolean matches(FlightOffer offer) {
        Objects.requireNonNull(offer, "offer");
        var itinerary = offer.itinerary();
        return (origin == null || origin.equals(itinerary.origin()))
                && (destination == null || destination.equals(itinerary.destination()))
                && (departureDate == null || departureDate.equals(itinerary.departureDate()))
                && (maxPrice == null || offer.finalPrice().compareTo(maxPrice) <= 0)
                && (carrier == null || itinerary.isOperatedBy(carrier));
    }

    public SearchCriteria withCursor(SearchCursor next) {
        return new SearchCriteria(origin, destination, departureDate, maxPrice, carrier, sort, pageSize, next);
    }

    public static final class Builder {
        private AirportCode origin;
        private AirportCode destination;
        private LocalDate departureDate;
        private Money maxPrice;
        private AirlineCode carrier;
        private SortOrder sort = SortOrder.PRICE_ASC;
        private int pageSize = DEFAULT_PAGE_SIZE;
        private SearchCursor cursor;

        private Builder() {
        }

        public Builder origin(AirportCode value) { this.origin = value; return this; }

        public Builder destination(AirportCode value) { this.destination = value; return this; }

        public Builder departureDate(LocalDate value) { this.departureDate = value; return this; }

        public Builder maxPrice(Money value) { this.maxPrice = value; return this; }

        public Builder carrier(AirlineCode value) { this.carrier = value; return this; }

        public Builder sort(SortOrder value) { this.sort = value; return this; }

        public Builder pageSize(int value) { this.pageSize = value; return this; }

        public Builder cursor(SearchCursor value) { this.cursor = value; return this; }

        public SearchCriteria build() {
            return new SearchCriteria(origin, destination, departureDate, maxPrice, carrier, sort, pageSize, cursor);
        }
    }
}
