package com.ota.flights.infrastructure.messaging;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Relays outbox rows to {@code flight.aggregated}, keyed by offer id. All sends of a batch are issued in order
 * (the idempotent producer keeps per-partition order) and then awaited together.
 */
public class KafkaOfferChangeSink implements OfferChangeSink {

    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final Duration timeout;

    public KafkaOfferChangeSink(KafkaTemplate<String, String> kafka, String topic, Duration timeout) {
        this.kafka = Objects.requireNonNull(kafka, "kafka");
        this.topic = Objects.requireNonNull(topic, "topic");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    @Override
    public void deliver(List<OutboxRecord> records) {
        List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>(records.size());
        for (OutboxRecord r : records) {
            var record = new ProducerRecord<>(topic, r.key(), r.payload());
            KafkaRawOfferPublisher.header(record, MessageHeaders.CHANGE_ID, r.changeId().toString());
            sends.add(kafka.send(record));
        }
        try {
            CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while relaying the outbox", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("could not relay " + records.size() + " changes to " + topic, e);
        }
    }
}
