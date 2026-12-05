package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.search.SearchCriteria;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Aggregated, priced offers: the search read model. */
public interface FlightOfferRepository {

    /**
     * Rows matching {@code criteria} (same semantics as {@code SearchCriteria.matches}), strictly after its
     * cursor, whose first departure is after {@code departingAfter}, in {@code criteria.sort()} order.
     *
     * @param limit maximum rows to return (the use case asks for pageSize + 1 to detect a next page)
     */
    List<FlightOffer> search(SearchCriteria criteria, Instant departingAfter, int limit);

    Optional<FlightOffer> findById(FlightOfferId id);

    List<FlightOffer> findByIds(Collection<FlightOfferId> ids);

    void upsertAll(Collection<FlightOffer> offers);

    void deleteByIds(Collection<FlightOfferId> ids);
}
