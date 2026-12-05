package com.ota.flights.application.port.out;

import com.ota.flights.application.port.in.OfferBatch;

/**
 * Hands a fetched batch to the ingestion pipeline: Kafka {@code flight.raw} in production (ADR-0005),
 * or directly to {@code IngestFlightsUseCase} in the in-process pipeline mode
 * ({@code flights.pipeline.mode=in-process}). Throws if the batch could not be handed over.
 */
public interface RawOfferPublisher {

    void publish(OfferBatch batch);
}
