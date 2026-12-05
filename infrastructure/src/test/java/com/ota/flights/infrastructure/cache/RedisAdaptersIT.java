package com.ota.flights.infrastructure.cache;

import com.ota.flights.application.contract.IdempotencyGuardContract;
import com.ota.flights.application.contract.SearchCachePortContract;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.IdempotencyGuard;
import com.ota.flights.application.port.out.IdempotencyGuard.Reservation;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.application.port.out.SearchCachePort;
import com.ota.flights.application.search.SearchCacheKeys;
import com.ota.flights.domain.search.SearchCriteria;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** The Redis adapters held to the in-memory fakes' contracts, plus their Redis-specific rules (needs Docker). */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("Redis adapters")
class RedisAdaptersIT {

    @BeforeEach
    void flush() {
        RedisSupport.flush();
    }

    @Nested
    @DisplayName("IdempotencyGuard")
    class Guard extends IdempotencyGuardContract {
        private final RedisIdempotencyGuard guard = new RedisIdempotencyGuard(RedisSupport.template());

        @Override
        protected IdempotencyGuard guard() {
            return guard;
        }

        @Override
        protected boolean expiresKeys() {
            return true;
        }

        @Test
        @DisplayName("a caller whose reservation expired cannot release or complete another caller's reservation")
        void ownerToken() {
            var slow = new RedisIdempotencyGuard(RedisSupport.template());
            var fast = new RedisIdempotencyGuard(RedisSupport.template());
            String key = UUID.randomUUID().toString();
            assertThat(slow.tryAcquire(key, Duration.ofMillis(100))).isEqualTo(Reservation.ACQUIRED);
            await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(25)).pollInSameThread() // reservations are per thread
                    .until(() -> fast.tryAcquire(key, Duration.ofMinutes(1)) == Reservation.ACQUIRED);

            slow.release(key);
            slow.complete(key, Duration.ofMinutes(5));

            assertThat(fast.tryAcquire(key, Duration.ofMinutes(1))).as("still the fast caller's").isEqualTo(Reservation.IN_PROGRESS);
            fast.complete(key, Duration.ofMinutes(5));
            assertThat(slow.tryAcquire(key, Duration.ofMinutes(1))).isEqualTo(Reservation.ALREADY_COMPLETED);
        }

        @Test
        @DisplayName("complete without a reservation (guard was down at acquire) marks a free key done but never steals a held one")
        void completeWithoutReservation() {
            var other = new RedisIdempotencyGuard(RedisSupport.template());
            String free = UUID.randomUUID().toString();
            guard.complete(free, Duration.ofMinutes(5));
            assertThat(guard.tryAcquire(free, Duration.ofMinutes(1))).isEqualTo(Reservation.ALREADY_COMPLETED);

            String held = UUID.randomUUID().toString();
            other.tryAcquire(held, Duration.ofMinutes(1));
            guard.complete(held, Duration.ofMinutes(5));
            assertThat(guard.tryAcquire(held, Duration.ofMinutes(1))).isEqualTo(Reservation.IN_PROGRESS);
        }

        @Test
        @DisplayName("in one instance, a thread whose reservation expired cannot release another thread's reservation")
        void ownerTokenPerThread() throws Exception {
            var shared = new RedisIdempotencyGuard(RedisSupport.template());
            String key = UUID.randomUUID().toString();
            assertThat(shared.tryAcquire(key, Duration.ofMillis(100))).isEqualTo(Reservation.ACQUIRED);
            Thread other = Thread.ofVirtual().start(() -> await().atMost(Duration.ofSeconds(5))
                    .pollInterval(Duration.ofMillis(25)).pollInSameThread()
                    .until(() -> shared.tryAcquire(key, Duration.ofMinutes(1)) == Reservation.ACQUIRED));
            other.join(Duration.ofSeconds(10));

            shared.release(key); // this thread's reservation expired long ago

            assertThat(shared.tryAcquire(key, Duration.ofMinutes(1))).as("still the other thread's")
                    .isEqualTo(Reservation.IN_PROGRESS);
        }

        @Test
        @DisplayName("a completed key expires after its completed TTL")
        void completedExpiry() {
            String key = UUID.randomUUID().toString();
            guard.tryAcquire(key, Duration.ofMinutes(1));
            guard.complete(key, Duration.ofMillis(150));
            await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(25)).pollInSameThread()
                    .until(() -> guard.tryAcquire(key, Duration.ofMinutes(1)) == Reservation.ACQUIRED);
        }
    }

    @Nested
    @DisplayName("SearchCachePort")
    class Cache extends SearchCachePortContract {
        private final RedisSearchCache cache = new RedisSearchCache(RedisSupport.template());

        @Override
        protected SearchCachePort cache() {
            return cache;
        }

        private final RouteKey madBcn = new RouteKey(airport("MAD"), airport("BCN"), DAY);

        @Test
        @DisplayName("an entry expires after its TTL")
        void ttl() {
            cache.put("search:v1:x", new SearchPage(List.of(), null, false), Duration.ofMillis(150));
            await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(25))
                    .until(() -> cache.get("search:v1:x").isEmpty());
        }

        @Test
        @DisplayName("eviction drops every page of the route and all route-less (wildcard) pages, not other routes")
        void manyPagesAndWildcards() {
            SearchPage page = new SearchPage(List.of(), null, false);
            String prefix = SearchCacheKeys.routePrefix(madBcn);
            IntStream.range(0, 1_200).forEach(i -> cache.put(prefix + "h:20:p" + i, page, Duration.ofMinutes(1)));
            String wildcard = SearchCacheKeys.of(SearchCriteria.builder().origin(airport("MAD")).build(), "h", null);
            cache.put(wildcard, page, Duration.ofMinutes(1));
            String otherRoute = SearchCacheKeys.routePrefix(new RouteKey(airport("MAD"), airport("JFK"), DAY)) + "h:20:first";
            cache.put(otherRoute, page, Duration.ofMinutes(1));

            cache.evictRoutes(List.of(madBcn));

            assertThat(IntStream.range(0, 1_200).mapToObj(i -> cache.get(prefix + "h:20:p" + i))).allMatch(Optional::isEmpty);
            assertThat(cache.get(wildcard)).isEmpty();
            assertThat(cache.get(otherRoute)).isPresent();

            cache.put(prefix + "h:20:p0", page, Duration.ofMinutes(1));
            assertThat(cache.get(prefix + "h:20:p0")).as("pages written after the eviction are served").isPresent();
        }

        @Test
        @DisplayName("eviction cost does not depend on the keyspace: no SCAN, even with 100k unrelated keys")
        void evictionIndependentOfKeyspace() {
            RedisSupport.template().executePipelined((org.springframework.data.redis.core.RedisCallback<Object>) c -> {
                for (int i = 0; i < 100_000; i++) {
                    c.stringCommands().set(("idem:v1:unrelated-" + i).getBytes(), "DONE".getBytes());
                }
                return null;
            });
            long scansBefore = scanCalls();

            cache.evictRoutes(List.of(madBcn, new RouteKey(airport("MAD"), airport("JFK"), DAY)));

            assertThat(scanCalls()).isEqualTo(scansBefore);
            assertThat(RedisSupport.template().keys(RedisSearchCache.GENERATION_PREFIX + "*")).hasSize(3);
            assertThat(RedisSupport.template().getExpire(
                    RedisSearchCache.generationKey(SearchCacheKeys.routePrefix(madBcn) + "h:20:first"))).isPositive();
        }

        @Test
        @DisplayName("a page may not outlive half of its generation counter's lifetime")
        void pageTtlBound() {
            assertThatThrownBy(() -> cache.put("search:v1:x", new SearchPage(List.of(), null, false), Duration.ofDays(1)))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("the generation counter is chosen by the key's route prefix")
        void generationKey() {
            String route = SearchCacheKeys.routePrefix(madBcn);
            assertThat(RedisSearchCache.generationKey(route + "h:20:abc:def"))
                    .isEqualTo(RedisSearchCache.GENERATION_PREFIX + route);
            assertThat(RedisSearchCache.generationKey(SearchCacheKeys.WILDCARD_PREFIX + "h:20:first"))
                    .isEqualTo(RedisSearchCache.GENERATION_PREFIX + SearchCacheKeys.WILDCARD_PREFIX);
        }

        @Test
        @DisplayName("an unreadable entry is a miss and is dropped")
        void unreadable() {
            RedisSupport.template().opsForValue().set("search:v1:bad#g0", "{not json");

            assertThat(cache.get("search:v1:bad")).isEmpty();
            assertThat(RedisSupport.template().hasKey("search:v1:bad#g0")).isFalse();
        }

        private static long scanCalls() {
            java.util.Properties stats = RedisSupport.template().execute(
                    (org.springframework.data.redis.core.RedisCallback<java.util.Properties>) c ->
                            c.serverCommands().info("commandstats"));
            String scan = stats == null ? null : stats.getProperty("cmdstat_scan");
            return scan == null ? 0 : Long.parseLong(scan.replaceAll("^calls=(\\d+),.*$", "$1"));
        }
    }
}
