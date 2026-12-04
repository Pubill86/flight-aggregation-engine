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

    /**
     * Insert or replace, recording the version of the rates that priced the offers (ADR-0005 rev 3, issue 3).
     */
    void upsertAll(Collection<FlightOffer> offers, long ratesVersion);

    void deleteByIds(Collection<FlightOfferId> ids);

    /** Records that the given offers are priced with {@code ratesVersion} without changing them (re-pricing). */
    void stampRatesVersion(Collection<FlightOfferId> ids, long ratesVersion);

    /**
     * Ids of offers priced with a rates version below {@code belowVersion}, in id order after {@code afterId}
     * (keyset; {@code null} for the first page), at most {@code limit} (ADR-0005 rev 3, issue 3).
     */
    List<FlightOfferId> findIdsToReprice(long belowVersion, FlightOfferId afterId, int limit);
}
