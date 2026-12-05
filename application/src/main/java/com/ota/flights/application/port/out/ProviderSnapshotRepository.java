package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.ProviderId;

import java.time.Instant;

/**
 * Per-(provider, route) high-water mark of applied snapshots (ADR-0005 rev 3, issue 1). Prevents an older
 * batch (DLQ replay, delayed delivery) from resurrecting quotes that a newer snapshot withdrew.
 */
public interface ProviderSnapshotRepository {

    /**
     * Must be the first write of the ingestion transaction. Atomically sets the mark to {@code fetchedAt} unless
     * the stored mark is newer ({@code INSERT … ON CONFLICT DO UPDATE … WHERE excluded.fetched_at >= fetched_at
     * RETURNING}) and holds the row lock until commit, which also serializes batches for the same route.
     *
     * @return {@code true} if the batch is at least as new as every snapshot applied so far
     */
    boolean advance(ProviderId provider, RouteKey route, Instant fetchedAt);

    /** Housekeeping: deletes marks of routes whose date is before {@code date}; returns the number deleted. */
    int deleteRoutesBefore(java.time.LocalDate date, int limit);
}
