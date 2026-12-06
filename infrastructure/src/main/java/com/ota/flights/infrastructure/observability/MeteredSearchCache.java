package com.ota.flights.infrastructure.observability;

import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.application.port.out.SearchCachePort;

import java.time.Duration;
import java.util.Collection;
import java.util.Objects;
import java.util.Optional;

/** Counts search cache hits, misses and errors around another {@link SearchCachePort} (spec §14). */
public final class MeteredSearchCache implements SearchCachePort {

    private final SearchCachePort delegate;
    private final FlightsMetrics metrics;

    public MeteredSearchCache(SearchCachePort delegate, FlightsMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    @Override
    public Lookup lookup(String key) {
        Lookup lookup;
        try {
            lookup = delegate.lookup(key);
        } catch (RuntimeException e) {
            metrics.cacheLookup(FlightsMetrics.CacheResult.ERROR);
            throw e;
        }
        metrics.cacheLookup(lookup.page().isPresent() ? FlightsMetrics.CacheResult.HIT : FlightsMetrics.CacheResult.MISS);
        return lookup;
    }

    @Override
    public void put(String key, SearchPage page, Duration ttl, long version) {
        delegate.put(key, page, ttl, version);
    }

    @Override
    public void evictRoutes(Collection<RouteKey> routes) {
        delegate.evictRoutes(routes);
    }
}
