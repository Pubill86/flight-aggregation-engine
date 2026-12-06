package com.ota.flights.infrastructure.cache;

import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.application.port.out.SearchCachePort;
import com.ota.flights.application.search.SearchCacheKeys;
import com.ota.flights.infrastructure.json.JsonCodec;
import com.ota.flights.infrastructure.json.MalformedMessageException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Search pages in Redis as JSON with a TTL, invalidated by <strong>generation</strong>: every route prefix (and the
 * wildcard prefix of searches without a full route) has a counter {@code searchgen:v1:<prefix>}, and a page is
 * stored under {@code <key>#g<generation>}. Eviction increments the counters of the changed routes and the wildcard
 * counter, so its cost is O(changed routes), independent of the keyspace (SCAN would walk every key, including
 * the idempotency keys). Superseded pages are unreachable and expire with their TTL.
 *
 * <p>A counter lives {@link #GENERATION_TTL} after its last eviction or page write; pages must expire well before
 * (enforced in {@link #put}), so a counter that expired and restarts can never expose an old page.
 * Errors propagate: the search use case treats the cache as optional.
 */
public class RedisSearchCache implements SearchCachePort {

    private static final Logger LOG = Logger.getLogger(RedisSearchCache.class.getName());
    static final String GENERATION_PREFIX = "searchgen:v1:";
    static final Duration GENERATION_TTL = Duration.ofDays(1);
    private static final Duration MAX_PAGE_TTL = GENERATION_TTL.dividedBy(2);

    /**
     * KEYS[1] generation counter, ARGV[1] logical key. Returns {physical key, generation, value}; the value is last
     * because Redis truncates a Lua array at its first nil.
     */
    private static final RedisScript<List> GET = RedisScript.of("""
            local generation = redis.call('GET', KEYS[1]) or '0'
            local physical = ARGV[1] .. '#g' .. generation
            return {physical, generation, redis.call('GET', physical)}""", List.class);

    /**
     * KEYS[1] generation counter, ARGV[1] logical key, ARGV[2] JSON, ARGV[3] page TTL ms, ARGV[4] counter TTL ms,
     * ARGV[5] generation seen by the lookup. Writes nothing (returns 0) if an eviction moved the generation since.
     */
    private static final RedisScript<Long> PUT = RedisScript.of("""
            local generation = redis.call('GET', KEYS[1])
            if (generation or '0') ~= ARGV[5] then
              return 0
            end
            if generation then
              redis.call('PEXPIRE', KEYS[1], ARGV[4])
            end
            redis.call('SET', ARGV[1] .. '#g' .. ARGV[5], ARGV[2], 'PX', ARGV[3])
            return 1""", Long.class);

    /** KEYS generation counters, ARGV[1] counter TTL ms. */
    private static final RedisScript<Long> BUMP = RedisScript.of("""
            for _, key in ipairs(KEYS) do
              redis.call('INCR', key)
              redis.call('PEXPIRE', key, ARGV[1])
            end
            return #KEYS""", Long.class);

    private final StringRedisTemplate redis;

    public RedisSearchCache(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis, "redis");
    }

    @Override
    public Lookup lookup(String key) {
        List<?> found = redis.execute(GET, List.of(generationKey(key)), key);
        if (found == null || found.size() < 2) {
            throw new IllegalStateException("unexpected cache read result for " + key);
        }
        long generation = Long.parseLong(String.valueOf(found.get(1)));
        if (found.size() < 3 || !(found.get(2) instanceof String text)) {
            return new Lookup(Optional.empty(), generation);
        }
        try {
            return new Lookup(Optional.of(JsonCodec.searchPage(text)), generation);
        } catch (MalformedMessageException e) {
            // e.g. written by an incompatible version during a rolling deploy: a miss, and drop it
            String physical = String.valueOf(found.get(0));
            LOG.log(Level.WARNING, "dropping unreadable cache entry " + physical, e);
            redis.unlink(physical);
            return new Lookup(Optional.empty(), generation);
        }
    }

    @Override
    public void put(String key, SearchPage page, Duration ttl, long version) {
        if (ttl == null || !ttl.isPositive() || ttl.compareTo(MAX_PAGE_TTL) > 0) {
            throw new IllegalArgumentException("page ttl must be positive and at most " + MAX_PAGE_TTL);
        }
        redis.execute(PUT, List.of(generationKey(key)), key, JsonCodec.searchPage(page),
                String.valueOf(ttl.toMillis()), String.valueOf(GENERATION_TTL.toMillis()), String.valueOf(version));
    }

    @Override
    public void evictRoutes(Collection<RouteKey> routes) {
        if (routes.isEmpty()) {
            return;
        }
        Set<String> counters = new LinkedHashSet<>();
        routes.forEach(route -> counters.add(GENERATION_PREFIX + SearchCacheKeys.routePrefix(route)));
        // pages of searches without a full route may contain any route
        counters.add(GENERATION_PREFIX + SearchCacheKeys.WILDCARD_PREFIX);
        redis.execute(BUMP, List.copyOf(counters), String.valueOf(GENERATION_TTL.toMillis()));
    }

    /** The counter of the prefix a key was built with: the wildcard prefix, or the route prefix (4 segments). */
    static String generationKey(String key) {
        return GENERATION_PREFIX + prefixOf(key);
    }

    private static String prefixOf(String key) {
        if (key.startsWith(SearchCacheKeys.WILDCARD_PREFIX)) {
            return SearchCacheKeys.WILDCARD_PREFIX;
        }
        if (key.startsWith(SearchCacheKeys.PREFIX)) {
            // search:v1:<origin>:<destination>:<date>:  (SearchCacheKeys.routePrefix)
            int end = SearchCacheKeys.PREFIX.length();
            for (int segment = 0; segment < 3 && end >= 0; segment++) {
                end = key.indexOf(':', end) + 1;
                if (end == 0) {
                    return key;
                }
            }
            return key.substring(0, end);
        }
        return key;
    }
}
