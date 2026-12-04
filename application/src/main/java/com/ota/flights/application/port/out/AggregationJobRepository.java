package com.ota.flights.application.port.out;

import com.ota.flights.application.job.AggregationJob;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AggregationJobRepository {

    /** Inserts a new job (or overwrites one unconditionally; used for the initial PENDING record). */
    void save(AggregationJob job);

    /**
     * Compare-and-set (ADR-0005 rev 3, issue 6): stores {@code job} only while the stored job is still
     * {@code PENDING} or {@code RUNNING}. Whichever of the executor or the abandoned-job sweeper writes a final
     * state first wins; the other's write is ignored.
     *
     * @return {@code true} if stored
     */
    boolean saveIfUnfinished(AggregationJob job);

    Optional<AggregationJob> findById(UUID id);

    /** {@code PENDING}/{@code RUNNING} jobs created before {@code before}, at most {@code limit}. */
    List<AggregationJob> findUnfinishedCreatedBefore(Instant before, int limit);

    /** Housekeeping: deletes final jobs completed before {@code before}; returns the number deleted. */
    int deleteFinishedBefore(Instant before, int limit);
}
