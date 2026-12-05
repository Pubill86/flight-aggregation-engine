package com.ota.flights.infrastructure.messaging;

import java.util.Objects;
import java.util.UUID;

/** One unsent outbox row: {@code key} is the offer id (the partition key of {@code flight.aggregated}). */
public record OutboxRecord(long id, UUID changeId, String key, String payload) {

    public OutboxRecord {
        Objects.requireNonNull(changeId, "changeId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(payload, "payload");
    }
}
