package com.ota.flights.application.port.in;

import com.ota.flights.domain.aggregation.AggregationStats;

import java.util.Objects;

/**
 * Outcome of ingesting one batch.
 *
 * @param stats domain counters; {@code null} unless {@code status == PROCESSED}
 */
public record IngestResult(Status status, AggregationStats stats, int created, int updated, int removed) {

    public enum Status {
        /** The batch was applied. */
        PROCESSED,
        /** The batch was applied before; nothing changed. Acknowledge the message. */
        DUPLICATE,
        /** Another consumer is applying it right now. Do not acknowledge; retry later. */
        IN_PROGRESS
    }

    public IngestResult {
        Objects.requireNonNull(status, "status");
        if ((status == Status.PROCESSED) != (stats != null)) {
            throw new IllegalArgumentException("stats are present exactly when the batch was processed");
        }
    }

    public static IngestResult duplicate() {
        return new IngestResult(Status.DUPLICATE, null, 0, 0, 0);
    }

    public static IngestResult inProgress() {
        return new IngestResult(Status.IN_PROGRESS, null, 0, 0, 0);
    }
}
