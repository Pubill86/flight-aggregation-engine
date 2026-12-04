package com.ota.flights.application.port.in;

/** Idempotent ingestion of a provider batch (ADR-0005, ADR-0007). Safe under at-least-once delivery. */
public interface IngestFlightsUseCase {

    IngestResult ingest(OfferBatch batch);
}
