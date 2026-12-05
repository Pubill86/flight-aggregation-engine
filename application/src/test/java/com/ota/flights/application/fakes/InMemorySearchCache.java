package com.ota.flights.application.fakes;

import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.application.port.out.SearchCachePort;
import com.ota.flights.application.search.SearchCacheKeys;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class InMemorySearchCache implements SearchCachePort {

    public final Map<String, SearchPage> entries = new LinkedHashMap<>();
    public final List<RouteKey> evicted = new ArrayList<>();
    public Duration lastTtl;
    /** Simulates a Redis outage. */
    public boolean down;

    @Override
    public Optional<SearchPage> get(String key) {
        if (down) {
            throw new IllegalStateException("cache down");
        }
        return Optional.ofNullable(entries.get(key));
    }

    @Override
    public void put(String key, SearchPage page, Duration ttl) {
        if (down) {
            throw new IllegalStateException("cache down");
        }
        lastTtl = ttl;
        entries.put(key, page);
    }

    @Override
    public void evictRoutes(Collection<RouteKey> routes) {
        if (down) {
            throw new IllegalStateException("cache down");
        }
        evicted.addAll(routes);
        for (RouteKey route : routes) {
            entries.keySet().removeIf(k -> k.startsWith(SearchCacheKeys.routePrefix(route)));
        }
    }
}
