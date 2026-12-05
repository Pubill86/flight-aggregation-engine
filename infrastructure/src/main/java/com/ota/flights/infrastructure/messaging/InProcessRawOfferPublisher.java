package com.ota.flights.infrastructure.messaging;

import com.ota.flights.application.port.in.IngestFlightsUseCase;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.RawOfferPublisher;

import java.util.Objects;
import java.util.logging.Logger;

/**
 * In-process pipeline mode ({@code flights.pipeline.mode=in-process}, ADR-0005): ingests the batch directly,
 * on the publishing thread. A failure propagates, so the aggregation job marks the provider FAILED exactly as
 * for a failed Kafka publish.
 */
public class InProcessRawOfferPublisher implements RawOfferPublisher {

    private static final Logger LOG = Logger.getLogger(InProcessRawOfferPublisher.class.getName());

    private final IngestFlightsUseCase ingest;

    public InProcessRawOfferPublisher(IngestFlightsUseCase ingest) {
        this.ingest = Objects.requireNonNull(ingest, "ingest");
    }

    @Override
    public void publish(OfferBatch batch) {
        IngestResult result = ingest.ingest(batch);
        if (result.status() == IngestResult.Status.IN_PROGRESS) {
            // only possible if the same event id is published twice concurrently; the first one applies it
            LOG.warning(() -> "batch " + batch.eventId() + " is already being ingested");
        }
    }
}
