package com.ota.flights.application.fakes;

import com.ota.flights.application.port.out.ProviderOfferKey;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderOffer;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class InMemoryProviderOfferRepository implements ProviderOfferRepository {

    public final Map<ProviderOfferKey, ProviderOffer> rows = new LinkedHashMap<>();
    /** Order of repository calls, to verify that groups are locked before they are read. */
    public final List<String> calls = new java.util.ArrayList<>();
    public final List<List<OfferGroupKey>> lockCalls = new java.util.ArrayList<>();
    /** Simulates a database failure on the next upsert. */
    public RuntimeException failNextUpsert;

    @Override
    public void lockGroups(Collection<OfferGroupKey> groupKeys) {
        calls.add("lock");
        lockCalls.add(List.copyOf(groupKeys));
    }

    @Override
    public List<ProviderOffer> findByGroupKeys(Collection<OfferGroupKey> groupKeys) {
        calls.add("findByGroupKeys");
        var keys = new HashSet<>(groupKeys);
        return rows.values().stream().filter(o -> keys.contains(o.groupKey())).toList();
    }

    @Override
    public List<ProviderOffer> findByKeys(Collection<ProviderOfferKey> keys) {
        calls.add("findByKeys");
        return keys.stream().map(rows::get).filter(java.util.Objects::nonNull).toList();
    }

    @Override
    public void upsertAll(Collection<ProviderOffer> offers) {
        if (failNextUpsert != null) {
            RuntimeException e = failNextUpsert;
            failNextUpsert = null;
            throw e;
        }
        offers.forEach(o -> rows.put(ProviderOfferKey.of(o), o));
    }

    @Override
    public void deleteByKeys(Collection<ProviderOfferKey> keys) {
        keys.forEach(rows::remove);
    }
}
