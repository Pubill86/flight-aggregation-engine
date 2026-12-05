package com.ota.flights.application.port.out;

import java.time.Instant;
import java.util.UUID;

/** Durable idempotency record (PostgreSQL), written in the same transaction as the business data. */
public interface ProcessedEventRepository {

    boolean exists(UUID eventId);

    /**
     * Records the event as processed. <strong>Must throw</strong> if {@code eventId} is already recorded (a unique
     * constraint, never {@code ON CONFLICT DO NOTHING}): two consumers that both passed {@link #exists} - e.g.
     * after a reservation expired mid-transaction - must not both commit, so the second transaction rolls back.
     */
    void record(UUID eventId, Instant processedAt);

    /** Housekeeping: deletes records older than {@code before} (retention 15 days, ADR-0005 rev 3); returns the number deleted. */
    int deleteRecordedBefore(Instant before, int limit);
}
