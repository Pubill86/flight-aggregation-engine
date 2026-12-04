package com.ota.flights.infrastructure.cache;

import com.ota.flights.application.port.out.IdempotencyGuard;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Redis fast-path duplicate filter (ADR-0007). A reservation stores a random owner token; {@code complete} and
 * {@code release} act only while the key still holds this caller's token (or, for {@code complete}, has expired),
 * so a caller whose reservation expired can never complete or release one that another consumer acquired
 * meanwhile. Every operation is a single atomic Lua script.
 */
public class RedisIdempotencyGuard implements IdempotencyGuard {

    static final String PREFIX = "idem:v1:";
    private static final String DONE = "done";

    private static final RedisScript<String> ACQUIRE = RedisScript.of("""
            local v = redis.call('GET', KEYS[1])
            if not v then
              redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
              return 'ACQUIRED'
            end
            if v == 'done' then return 'ALREADY_COMPLETED' end
            return 'IN_PROGRESS'""", String.class);

    private static final RedisScript<Long> COMPLETE = RedisScript.of("""
            local v = redis.call('GET', KEYS[1])
            if v == ARGV[1] or not v then
              redis.call('SET', KEYS[1], 'done', 'PX', ARGV[2])
              return 1
            end
            return 0""", Long.class);

    private static final RedisScript<Long> RELEASE = RedisScript.of("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
              return redis.call('DEL', KEYS[1])
            end
            return 0""", Long.class);

    private final StringRedisTemplate redis;
    /**
     * Tokens of the reservations this instance holds, per key <em>and thread</em>: the ingestion use case acquires
     * and completes or releases on one thread, so a caller whose reservation expired cannot release or complete
     * the reservation another thread of this instance took over for the same key.
     */
    private final Map<Holder, String> owned = new ConcurrentHashMap<>();

    private record Holder(String key, long threadId) {
        static Holder of(String key) {
            return new Holder(key, Thread.currentThread().threadId());
        }
    }

    public RedisIdempotencyGuard(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis, "redis");
    }

    @Override
    public Reservation tryAcquire(String key, Duration ttl) {
        requirePositive(ttl);
        String token = UUID.randomUUID().toString();
        Reservation result = Reservation.valueOf(
                redis.execute(ACQUIRE, List.of(PREFIX + key), token, String.valueOf(ttl.toMillis())));
        if (result == Reservation.ACQUIRED) {
            owned.put(Holder.of(key), token);
        }
        return result;
    }

    @Override
    public void complete(String key, Duration ttl) {
        requirePositive(ttl);
        String token = owned.remove(Holder.of(key));
        redis.execute(COMPLETE, List.of(PREFIX + key), token == null ? DONE + ":none" : token,
                String.valueOf(ttl.toMillis()));
    }

    @Override
    public void release(String key) {
        String token = owned.remove(Holder.of(key));
        if (token != null) {
            redis.execute(RELEASE, List.of(PREFIX + key), token);
        }
    }

    private static void requirePositive(Duration ttl) {
        if (ttl == null || !ttl.isPositive()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
    }
}
