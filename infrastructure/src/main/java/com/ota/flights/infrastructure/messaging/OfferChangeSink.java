package com.ota.flights.infrastructure.messaging;

import java.util.List;

/**
 * Where the outbox relay delivers changes: Kafka, or in-process subscribers
 * ({@code flights.pipeline.mode=in-process}, ADR-0005).
 */
public interface OfferChangeSink {

    /** Delivers every record, in order, or throws; the relay then retries the same rows later. */
    void deliver(List<OutboxRecord> records);
}
