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
    /** Fails reads only, so a write that follows a failed read would be visible. */
    public boolean lookupFails;
    public int putCalls;

    /** One version for all keys: stricter than per-route generations, which is enough for a fake. */
    private long version;

    @Override
    public Lookup lookup(String key) {
        if (down || lookupFails) {
            throw new IllegalStateException("cache down");
        }
        return new Lookup(Optional.ofNullable(entries.get(key)), version);
    }

    @Override
    public void put(String key, SearchPage page, Duration ttl, long readVersion) {
        if (down) {
            throw new IllegalStateException("cache down");
        }
        putCalls++;
        lastTtl = ttl;
        if (readVersion == version) {
            entries.put(key, page);
        }
    }

    @Override
    public void evictRoutes(Collection<RouteKey> routes) {
        if (down) {
            throw new IllegalStateException("cache down");
        }
        version++;
        evicted.addAll(routes);
        for (RouteKey route : routes) {
            entries.keySet().removeIf(k -> k.startsWith(SearchCacheKeys.routePrefix(route)));
        }
    }
}
