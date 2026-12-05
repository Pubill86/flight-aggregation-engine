package com.ota.flights.application.port.in;

import com.ota.flights.domain.aggregation.AggregationStats;

import java.util.Objects;

/**
 * Outcome of ingesting one batch.
 *
 * @param stats       domain counters; {@code null} unless {@code status == PROCESSED}
 * @param withdrawn   stored quotes of this provider on this route that the batch no longer contains
 * @param staleQuotes batch quotes ignored because a newer quote is already stored (ADR-0005 rev 3, issue 5)
 */
public record IngestResult(Status status, AggregationStats stats, int created, int updated, int removed,
                           int withdrawn, int staleQuotes) {

    public enum Status {
        /** The batch was applied. */
        PROCESSED,
        /** The batch was applied before; nothing changed. Acknowledge the message. */
        DUPLICATE,
        /** Another consumer is applying it right now. Do not acknowledge; retry later ({@code nack}). */
        IN_PROGRESS,
        /**
         * The batch is older than a snapshot already applied for its provider and route, or older than the
         * maximum quote age: it was recorded as processed and changed nothing else. Acknowledge the message.
         */
        STALE
    }

    public IngestResult {
        Objects.requireNonNull(status, "status");
        if ((status == Status.PROCESSED) != (stats != null)) {
            throw new IllegalArgumentException("stats are present exactly when the batch was processed");
        }
        if (created < 0 || updated < 0 || removed < 0 || withdrawn < 0 || staleQuotes < 0) {
            throw new IllegalArgumentException("counters must not be negative");
        }
    }

    public static IngestResult duplicate() {
        return new IngestResult(Status.DUPLICATE, null, 0, 0, 0, 0, 0);
    }

    public static IngestResult inProgress() {
        return new IngestResult(Status.IN_PROGRESS, null, 0, 0, 0, 0, 0);
    }

    public static IngestResult stale() {
        return new IngestResult(Status.STALE, null, 0, 0, 0, 0, 0);
    }
}
