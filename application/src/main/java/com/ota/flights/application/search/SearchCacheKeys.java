package com.ota.flights.application.search;

import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.search.SearchCriteria;

/**
 * Cache key layout (ADR-0007):
 * {@code search:v1:<origin>:<destination>:<date>:<filterHash>:<pageSize>:<cursor|first>}.
 * Queries without a full route use {@code *} segments; no route prefix covers them, so the Redis adapter drops
 * them on every eviction.
 */
public final class SearchCacheKeys {

    public static final String PREFIX = "search:v1:";
    public static final String WILDCARD_PREFIX = PREFIX + "*:";

    private SearchCacheKeys() {
    }

    public static String of(SearchCriteria criteria, String filterHash, String cursorToken) {
        String route = criteria.origin() != null && criteria.destination() != null && criteria.departureDate() != null
                ? routePrefix(new RouteKey(criteria.origin(), criteria.destination(), criteria.departureDate()))
                : WILDCARD_PREFIX;
        return route + filterHash + ":" + criteria.pageSize() + ":" + (cursorToken == null ? "first" : cursorToken);
    }

    public static String routePrefix(RouteKey route) {
        return PREFIX + route.origin().value() + ":" + route.destination().value() + ":" + route.departureDate() + ":";
    }
}
