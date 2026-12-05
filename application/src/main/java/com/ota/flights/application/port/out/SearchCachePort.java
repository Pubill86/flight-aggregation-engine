package com.ota.flights.application.port.out;

import com.ota.flights.application.port.in.SearchPage;

import java.time.Duration;
import java.util.Collection;
import java.util.Optional;

/**
 * Search result cache (Redis). Keys are built by {@code SearchCacheKeys}; a key starts with the
 * route prefix so {@link #evictRoutes} can drop every page of a route. Implementations may also drop
 * route-less ({@code *}) pages on eviction, since no route prefix covers them. Implementations may throw
 * on outage; the use case then degrades to an uncached search.
 */
public interface SearchCachePort {

    Optional<SearchPage> get(String key);

    void put(String key, SearchPage page, Duration ttl);

    void evictRoutes(Collection<RouteKey> routes);
}
