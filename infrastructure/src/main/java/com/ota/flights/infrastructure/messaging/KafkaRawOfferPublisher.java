package com.ota.flights.infrastructure.messaging;

import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.RawOfferPublisher;
import com.ota.flights.infrastructure.json.JsonCodec;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Publishes a batch to {@code flight.raw}, keyed by route so one route's batches are applied in order by one
 * consumer (ADR-0005 rev 3). Synchronous: the call returns once the broker acknowledged ({@code acks=all},
 * idempotent producer), and throws otherwise, so the aggregation job marks the provider FAILED.
 */
public class KafkaRawOfferPublisher implements RawOfferPublisher {

    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final Duration timeout;

    public KafkaRawOfferPublisher(KafkaTemplate<String, String> kafka, String topic, Duration timeout) {
        this.kafka = Objects.requireNonNull(kafka, "kafka");
        this.topic = Objects.requireNonNull(topic, "topic");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    @Override
    public void publish(OfferBatch batch) {
        var record = new ProducerRecord<>(topic, batch.route().asKey(), JsonCodec.offerBatch(batch));
        header(record, MessageHeaders.EVENT_ID, batch.eventId().toString());
        header(record, MessageHeaders.PROVIDER, batch.provider().value());
        header(record, MessageHeaders.CORRELATION_ID, batch.correlationId());
        header(record, MessageHeaders.SCHEMA_VERSION, String.valueOf(JsonCodec.SCHEMA_VERSION));
        try {
            kafka.send(record).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while publishing batch " + batch.eventId(), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("could not publish batch " + batch.eventId() + " to " + topic, e);
        }
    }

    static void header(ProducerRecord<String, String> record, String name, String value) {
        if (value != null) {
            record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
        }
    }
}
