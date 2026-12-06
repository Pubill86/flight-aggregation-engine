package com.ota.flights.infrastructure.messaging;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/**
 * Re-publishes one dead letter to the raw topic unchanged (same key, value and event id), without the
 * dead-letter diagnostics headers (ADR-0005 rev 3, replay). Records that are stale or already applied are absorbed
 * by the snapshot mark and the processed-event table; non-retryable records fail again until the code is fixed.
 * Reads with its own consumer and never commits offsets, so it does not disturb any consumer group.
 */
public class DeadLetterReplayer {

    private final ConsumerFactory<String, String> consumers;
    private final KafkaTemplate<String, String> kafka;
    private final PipelineProperties properties;
    private final Clock clock;

    public DeadLetterReplayer(ConsumerFactory<String, String> consumers, KafkaTemplate<String, String> kafka,
                              PipelineProperties properties, Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.consumers = Objects.requireNonNull(consumers, "consumers");
        this.kafka = Objects.requireNonNull(kafka, "kafka");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    /**
     * A replayed dead letter.
     *
     * @param eventId the record's {@code x-event-id} header, or {@code null} if it has none (e.g. a record that was
     *                never a valid batch)
     */
    public record Replayed(String eventId) {
    }

    /** @return the replayed record, or empty if there is no dead letter at that position */
    public Optional<Replayed> replay(int partition, long offset) {
        Optional<ConsumerRecord<String, String>> deadLetter = read(partition, offset);
        if (deadLetter.isEmpty()) {
            return Optional.empty();
        }
        ConsumerRecord<String, String> dead = deadLetter.get();
        var record = new ProducerRecord<>(properties.rawTopic(), dead.key(), dead.value());
        String eventId = null;
        for (Header h : dead.headers()) {
            if (h.key().startsWith("kafka_") || h.key().equals(MessageHeaders.FAILURE_CLASS)
                    || h.key().equals(MessageHeaders.DELIVERY_ATTEMPTS)) {
                continue;
            }
            record.headers().add(h);
            if (h.key().equals(MessageHeaders.EVENT_ID)) {
                eventId = new String(h.value(), java.nio.charset.StandardCharsets.UTF_8);
            }
        }
        try {
            kafka.send(record).get(properties.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("could not replay dead letter " + partition + "@" + offset, e);
        }
        return Optional.of(new Replayed(eventId));
    }

    private Optional<ConsumerRecord<String, String>> read(int partition, long offset) {
        Properties overrides = new Properties();
        overrides.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        overrides.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "1");
        try (Consumer<String, String> consumer = consumers.createConsumer("flights-dlq-replay", "dlq-replay", null, overrides)) {
            TopicPartition tp = new TopicPartition(properties.deadLetterTopic(), partition);
            consumer.assign(List.of(tp));
            Long end = consumer.endOffsets(List.of(tp)).get(tp);
            if (end == null || offset >= end) {
                return Optional.empty(); // nothing written there yet
            }
            consumer.seek(tp, offset);
            Instant deadline = clock.instant().plusSeconds(10);
            while (clock.instant().isBefore(deadline)) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    if (r.offset() == offset) {
                        return Optional.of(r);
                    }
                    return Optional.empty(); // the offset no longer exists (compacted or past retention)
                }
            }
            return Optional.empty();
        }
    }
}
