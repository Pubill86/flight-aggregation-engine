package com.ota.flights.application.port.out;

import com.ota.flights.application.port.in.SearchPage;

import java.time.Duration;
import java.util.Collection;
import java.util.Objects;
import java.util.Optional;

/**
 * Search result cache (Redis). Keys are built by {@code SearchCacheKeys}; a key starts with the
 * route prefix so {@link #evictRoutes} can drop every page of a route. Implementations may also drop
 * route-less ({@code *}) pages on eviction, since no route prefix covers them. Implementations may throw
 * on outage; the use case then degrades to an uncached search.
 */
public interface SearchCachePort {

    /**
     * One cache read.
     *
     * @param version the version of the key's pages at read time; changes on every eviction that covers the key
     */
    record Lookup(Optional<SearchPage> page, long version) {
        public Lookup {
            Objects.requireNonNull(page, "page");
        }
    }

    /** Reads a page and the version to pass to {@link #put(String, SearchPage, Duration, long)}. */
    Lookup lookup(String key);

    /** Returns the cached page, if any; for callers that will not {@link #put} what they read. */
    default Optional<SearchPage> get(String key) {
        return lookup(key).page();
    }

    /**
     * Stores a page unless an eviction covering its key happened after the {@link #lookup} that returned
     * {@code version}: a page read from the database before an ingestion committed must not outlive the eviction.
     */
    void put(String key, SearchPage page, Duration ttl, long version);

    /**
     * Stores a page under whatever version is current, <strong>without</strong> the eviction guard: a page read from
     * the database must go through {@link #lookup} and {@link #put(String, SearchPage, Duration, long)} instead.
     * Intended for tests and for pages that do not depend on stored offers.
     */
    default void put(String key, SearchPage page, Duration ttl) {
        put(key, page, ttl, lookup(key).version());
    }

    /** Drops every page of these routes, and the route-less pages, which may contain any route. */
    void evictRoutes(Collection<RouteKey> routes);
}
