package com.ota.flights.application.fakes;

import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.search.SearchCriteria;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Reference implementation of the search contract, built on the domain's own semantics. */
public class InMemoryFlightOfferRepository implements FlightOfferRepository {

    public final Map<FlightOfferId, FlightOffer> rows = new LinkedHashMap<>();
    public int searchCalls;
    public int upsertCalls;

    @Override
    public List<FlightOffer> search(SearchCriteria criteria, Instant departingAfter, int limit) {
        searchCalls++;
        return rows.values().stream()
                .filter(criteria::matches)
                .filter(o -> o.itinerary().legs().getFirst().departure().toInstant().isAfter(departingAfter))
                .filter(o -> criteria.cursor() == null || criteria.cursor().admits(o))
                .sorted(criteria.sort().comparator())
                .limit(limit)
                .toList();
    }

    @Override
    public Optional<FlightOffer> findById(FlightOfferId id) {
        return Optional.ofNullable(rows.get(id));
    }

    @Override
    public List<FlightOffer> findByIds(Collection<FlightOfferId> ids) {
        return ids.stream().map(rows::get).filter(java.util.Objects::nonNull).toList();
    }

    @Override
    public void upsertAll(Collection<FlightOffer> offers) {
        upsertCalls++;
        offers.forEach(o -> rows.put(o.id(), o));
    }

    @Override
    public void deleteByIds(Collection<FlightOfferId> ids) {
        ids.forEach(rows::remove);
    }

    public void add(FlightOffer... offers) {
        for (FlightOffer o : offers) {
            rows.put(o.id(), o);
        }
    }
}
