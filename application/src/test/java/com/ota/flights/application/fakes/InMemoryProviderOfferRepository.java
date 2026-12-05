package com.ota.flights.application.fakes;

import com.ota.flights.application.port.out.ProviderOfferKey;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** In-memory provider quotes with versions; implements the full predicate of every set-based delete. */
public class InMemoryProviderOfferRepository implements ProviderOfferRepository {

    public final Map<ProviderOfferKey, ProviderOffer> rows = new LinkedHashMap<>();
    public final Map<ProviderOfferKey, Instant> fetchedAt = new LinkedHashMap<>();
    /** Order of repository calls, to verify that groups are locked before they are read. */
    public final List<String> calls = new ArrayList<>();
    public final List<List<OfferGroupKey>> lockCalls = new ArrayList<>();
    /** Simulates a database failure on the next upsert. */
    public RuntimeException failNextUpsert;

    /** Test setup: stores a quote as if a batch fetched at {@code at} had written it. */
    public void store(ProviderOffer offer, Instant at) {
        rows.put(ProviderOfferKey.of(offer), offer);
        fetchedAt.put(ProviderOfferKey.of(offer), at);
    }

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
        return keys.stream().map(rows::get).filter(Objects::nonNull).toList();
    }

    @Override
    public Map<ProviderOfferKey, Instant> fetchedAtOf(Collection<ProviderOfferKey> keys) {
        Map<ProviderOfferKey, Instant> result = new LinkedHashMap<>();
        keys.forEach(k -> {
            if (fetchedAt.containsKey(k)) {
                result.put(k, fetchedAt.get(k));
            }
        });
        return result;
    }

    @Override
    public List<ProviderOfferKey> findKeysByProviderAndRoute(ProviderId provider, RouteKey route, Instant olderThan) {
        calls.add("findKeysByProviderAndRoute");
        return rows.entrySet().stream()
                .filter(e -> e.getValue().provider().equals(provider) && RouteKey.of(e.getValue()).equals(route)
                        && fetchedAt.get(e.getKey()).isBefore(olderThan))
                .map(Map.Entry::getKey).toList();
    }

    @Override
    public void upsertAll(Collection<ProviderOffer> offers, Instant at) {
        if (failNextUpsert != null) {
            RuntimeException e = failNextUpsert;
            failNextUpsert = null;
            throw e;
        }
        offers.forEach(o -> store(o, at));
    }

    @Override
    public void deleteByKeys(Collection<ProviderOfferKey> keys) {
        keys.forEach(k -> {
            rows.remove(k);
            fetchedAt.remove(k);
        });
    }

    @Override
    public List<ProviderOffer> withdrawLocked(ProviderId provider, RouteKey route, Collection<ProviderOfferKey> keys,
                                              Collection<OfferGroupKey> lockedGroups, Instant olderThan) {
        calls.add("withdrawLocked");
        var locked = new HashSet<>(lockedGroups);
        List<ProviderOffer> deleted = new ArrayList<>();
        for (ProviderOfferKey key : keys) {
            ProviderOffer row = rows.get(key);
            if (row != null && row.provider().equals(provider) && RouteKey.of(row).equals(route)
                    && locked.contains(row.groupKey()) && fetchedAt.get(key).isBefore(olderThan)) {
                deleted.add(row);
                rows.remove(key);
                fetchedAt.remove(key);
            }
        }
        return deleted;
    }

    @Override
    public List<ProviderOfferKey> findStaleKeys(Instant olderThan, int limit) {
        return rows.keySet().stream().filter(k -> fetchedAt.get(k).isBefore(olderThan)).limit(limit).toList();
    }

    @Override
    public List<ProviderOffer> expireLocked(Collection<ProviderOfferKey> keys, Collection<OfferGroupKey> lockedGroups,
                                            Instant olderThan) {
        calls.add("expireLocked");
        var locked = new HashSet<>(lockedGroups);
        List<ProviderOffer> deleted = new ArrayList<>();
        for (ProviderOfferKey key : keys) {
            ProviderOffer row = rows.get(key);
            if (row != null && locked.contains(row.groupKey()) && fetchedAt.get(key).isBefore(olderThan)) {
                deleted.add(row);
                rows.remove(key);
                fetchedAt.remove(key);
            }
        }
        return deleted;
    }

    @Override
    public List<OfferGroupKey> findDepartedGroupKeys(Instant before, int limit) {
        return rows.values().stream()
                .filter(o -> !o.itinerary().legs().getFirst().departure().toInstant().isAfter(before))
                .map(ProviderOffer::groupKey).distinct().limit(limit).toList();
    }

    @Override
    public void deleteGroupsLocked(Collection<OfferGroupKey> lockedGroups) {
        var locked = new HashSet<>(lockedGroups);
        rows.entrySet().removeIf(e -> {
            boolean drop = locked.contains(e.getValue().groupKey());
            if (drop) {
                fetchedAt.remove(e.getKey());
            }
            return drop;
        });
    }
}
