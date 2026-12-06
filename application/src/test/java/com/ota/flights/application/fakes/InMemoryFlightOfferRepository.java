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
    /** Runs inside {@link #search}, e.g. to simulate an ingestion committing while a search reads. */
    public Runnable duringSearch = () -> { };
    public final Map<FlightOfferId, Long> ratesVersions = new LinkedHashMap<>();

    @Override
    public List<FlightOffer> search(SearchCriteria criteria, Instant departingAfter, int limit) {
        searchCalls++;
        List<FlightOffer> found = rows.values().stream()
                .filter(criteria::matches)
                .filter(o -> o.itinerary().legs().getFirst().departure().toInstant().isAfter(departingAfter))
                .filter(o -> criteria.cursor() == null || criteria.cursor().admits(o))
                .sorted(criteria.sort().comparator())
                .limit(limit)
                .toList();
        duringSearch.run();
        return found;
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
    public void upsertAll(Collection<FlightOffer> offers, long ratesVersion) {
        upsertCalls++;
        offers.forEach(o -> {
            rows.put(o.id(), o);
            ratesVersions.put(o.id(), ratesVersion);
        });
    }

    @Override
    public void deleteByIds(Collection<FlightOfferId> ids) {
        ids.forEach(id -> {
            rows.remove(id);
            ratesVersions.remove(id);
        });
    }

    @Override
    public void stampRatesVersion(Collection<FlightOfferId> ids, long ratesVersion) {
        ids.forEach(id -> {
            if (rows.containsKey(id)) {
                ratesVersions.put(id, ratesVersion);
            }
        });
    }

    @Override
    public List<FlightOfferId> findIdsToReprice(long belowVersion, FlightOfferId afterId, int limit) {
        return rows.keySet().stream()
                .filter(id -> ratesVersions.getOrDefault(id, 0L) < belowVersion)
                .sorted(java.util.Comparator.comparing(FlightOfferId::toString))
                .filter(id -> afterId == null || id.toString().compareTo(afterId.toString()) > 0)
                .limit(limit).toList();
    }

    public void add(FlightOffer... offers) {
        for (FlightOffer o : offers) {
            rows.put(o.id(), o);
        }
    }
}
