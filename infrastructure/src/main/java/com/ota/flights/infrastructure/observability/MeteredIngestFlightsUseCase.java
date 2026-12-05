package com.ota.flights.infrastructure.observability;

import com.ota.flights.application.port.in.IngestFlightsUseCase;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.OfferBatch;

import java.util.Objects;

/** Records the offer counters of each ingested batch (spec §14); a failing batch is not counted. */
public final class MeteredIngestFlightsUseCase implements IngestFlightsUseCase {

    private final IngestFlightsUseCase delegate;
    private final FlightsMetrics metrics;

    public MeteredIngestFlightsUseCase(IngestFlightsUseCase delegate, FlightsMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    @Override
    public IngestResult ingest(OfferBatch batch) {
        IngestResult result = delegate.ingest(batch);
        metrics.ingested(batch, result);
        return result;
    }
}
