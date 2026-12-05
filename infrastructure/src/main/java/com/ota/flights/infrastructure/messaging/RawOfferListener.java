package com.ota.flights.infrastructure.messaging;

import com.ota.flights.application.port.in.IngestFlightsUseCase;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.infrastructure.json.JsonCodec;
import com.ota.flights.infrastructure.observability.LogContext;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;

import java.time.Duration;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Consumes {@code flight.raw} (ADR-0005 rev 3). The offset is acknowledged after the use case returned
 * (at-least-once; duplicates are absorbed by the idempotency guard and {@code processed_event}). A batch another
 * consumer is ingesting right now is re-seeked after 1 s without counting as a failure. Exceptions go to the
 * container's error handler, which retries or dead-letters them by {@link FailureClassifier}.
 */
public class RawOfferListener {

    private static final Logger LOG = Logger.getLogger(RawOfferListener.class.getName());
    static final Duration IN_PROGRESS_DELAY = Duration.ofSeconds(1);

    private final IngestFlightsUseCase ingest;

    public RawOfferListener(IngestFlightsUseCase ingest) {
        this.ingest = Objects.requireNonNull(ingest, "ingest");
    }

    // idIsGroup = false: the consumer group comes from spring.kafka.consumer.group-id, not from the listener id.
    @KafkaListener(id = "raw-offers", idIsGroup = false, topics = "${flights.pipeline.raw-topic:flight.raw}",
            containerFactory = "rawOfferContainerFactory")
    public void onRecord(ConsumerRecord<String, String> record, Acknowledgment ack) {
        OfferBatch batch = JsonCodec.offerBatch(record.value());
        try (var c = MDC.putCloseable(LogContext.CORRELATION_ID, batch.correlationId());
             var p = MDC.putCloseable(LogContext.PROVIDER, batch.provider().value());
             var e = MDC.putCloseable(LogContext.EVENT_ID, batch.eventId().toString())) {
            IngestResult result = ingest.ingest(batch);
            if (result.status() == IngestResult.Status.IN_PROGRESS) {
                LOG.fine(() -> "batch " + batch.eventId() + " in progress elsewhere; retrying in " + IN_PROGRESS_DELAY);
                ack.nack(IN_PROGRESS_DELAY);
                return;
            }
            ack.acknowledge();
            LOG.log(Level.FINE, () -> "batch " + batch.eventId() + " from " + batch.provider() + ": " + result.status());
        }
    }
}
