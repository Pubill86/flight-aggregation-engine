package com.ota.flights.application.port.in;

import com.ota.flights.domain.model.FlightOffer;

import java.util.List;
import java.util.Objects;

/**
 * One keyset page. {@code nextCursor} is {@code null} on the last page.
 * {@code fromCache} tells the caller the page was served from the search cache.
 */
public record SearchPage(List<FlightOffer> items, String nextCursor, boolean fromCache) {

    public SearchPage {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
    }

    public boolean hasNext() {
        return nextCursor != null;
    }

    public SearchPage asCached() {
        return new SearchPage(items, nextCursor, true);
    }
}
