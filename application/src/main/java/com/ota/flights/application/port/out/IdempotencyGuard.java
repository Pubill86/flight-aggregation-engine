package com.ota.flights.application.port.out;

import java.time.Duration;

/**
 * Fast distributed duplicate filter (Redis {@code SET NX PX}). Never the only source of correctness:
 * {@link ProcessedEventRepository} is (ADR-0007). Callers therefore tolerate an unavailable guard: any method
 * may throw, and ingestion proceeds on the durable check alone.
 * <p>
 * The reservation TTL must exceed the longest expected ingestion transaction. Adapters should store an owner
 * token so that {@code complete}/{@code release} never act on a reservation another caller acquired after
 * expiry. A caller is a thread: {@code tryAcquire} and the matching {@code complete} or {@code release} run on
 * the same thread (as {@code IngestFlightsService} does), so two threads of one instance are distinct callers.
 */
public interface IdempotencyGuard {

    enum Reservation {
        /** This caller now owns the key until {@code complete} or {@code release} (or the TTL expires). */
        ACQUIRED,
        /** Another caller holds the key right now. */
        IN_PROGRESS,
        /** The key was completed before. */
        ALREADY_COMPLETED
    }

    Reservation tryAcquire(String key, Duration ttl);

    /** Marks the key done after the durable commit; kept for {@code ttl} as a fast-path duplicate answer. */
    void complete(String key, Duration ttl);

    /** Drops a reservation after a failure so a retry can proceed immediately. */
    void release(String key);
}
