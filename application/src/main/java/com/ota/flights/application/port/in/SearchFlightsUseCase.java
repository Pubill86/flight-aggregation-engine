package com.ota.flights.application.port.in;

import com.ota.flights.application.cursor.InvalidCursorException;

/** Keyset-paginated, cached flight search (ADR-0004, ADR-0007). */
public interface SearchFlightsUseCase {

    /**
     * @throws InvalidRequestException if any filter is invalid
     * @throws InvalidCursorException  if the cursor is forged, malformed or issued for other filters
     */
    SearchPage search(SearchFlightsQuery query);
}
