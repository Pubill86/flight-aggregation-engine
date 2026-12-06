package com.ota.flights.application.contract;

import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.application.port.out.SearchCachePort;
import com.ota.flights.application.search.SearchCacheKeys;
import com.ota.flights.domain.search.SearchCriteria;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.madJfk;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.priced;
import static com.ota.flights.application.Fixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;

public abstract class SearchCachePortContract {

    private static final RouteKey MAD_BCN = new RouteKey(airport("MAD"), airport("BCN"), DAY);

    protected abstract SearchCachePort cache();

    private static String key(String destination, String cursor) {
        SearchCriteria criteria = SearchCriteria.builder().origin(airport("MAD")).destination(airport(destination))
                .departureDate(DAY).build();
        return SearchCacheKeys.of(criteria, "0123456789abcdef", cursor);
    }

    @Test
    @DisplayName("a page round-trips exactly (offers, prices with scale, offsets, next cursor)")
    void roundTrip() {
        SearchPage page = new SearchPage(List.of(priced(offer(ALPHA, "A1", madBcn(), eur("80.50"))),
                priced(offer(ALPHA, "A2", madBcn("VY", "1", 30), usd("100")))), "next.token", false);
        cache().put(key("BCN", null), page, Duration.ofMinutes(1));

        assertThat(cache().get(key("BCN", null))).contains(page);
        assertThat(cache().get(key("BCN", "other"))).isEmpty();
    }

    @Test
    @DisplayName("a page computed before an eviction of its route is not stored after it (no stale page under the new generation)")
    void putAfterEvictionIsDropped() {
        SearchPage stale = new SearchPage(List.of(priced(offer(ALPHA, "OLD", madBcn(), eur("99")))), null, false);
        SearchCachePort.Lookup miss = cache().lookup(key("BCN", null));
        assertThat(miss.page()).isEmpty();

        cache().evictRoutes(List.of(MAD_BCN)); // ingestion commits while the search reads the database
        cache().put(key("BCN", null), stale, Duration.ofMinutes(1), miss.version());

        assertThat(cache().get(key("BCN", null))).as("the stale page was discarded").isEmpty();
        SearchCachePort.Lookup fresh = cache().lookup(key("BCN", null));
        SearchPage current = new SearchPage(List.of(), null, false);
        cache().put(key("BCN", null), current, Duration.ofMinutes(1), fresh.version());
        assertThat(cache().get(key("BCN", null))).as("a page read after the eviction is stored").contains(current);
    }

    @Test
    @DisplayName("evicting a route drops all its pages and nothing else")
    void evictRoute() {
        SearchPage page = new SearchPage(List.of(), null, false);
        cache().put(key("BCN", null), page, Duration.ofMinutes(1));
        cache().put(key("BCN", "p2"), page, Duration.ofMinutes(1));
        cache().put(key("JFK", null), new SearchPage(List.of(priced(offer(ALPHA, "J", madJfk(), eur("1")))), null, false),
                Duration.ofMinutes(1));

        cache().evictRoutes(List.of(MAD_BCN));

        assertThat(cache().get(key("BCN", null))).isEmpty();
        assertThat(cache().get(key("BCN", "p2"))).isEmpty();
        assertThat(cache().get(key("JFK", null))).isPresent();
    }
}
