package com.ota.flights.infrastructure.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Pipeline settings (ADR-0005 rev 3).
 *
 * @param mode             {@code kafka} (default) or {@code in-process} (no broker: local runs and fast tests)
 * @param rawTopic         raw batches; its dead-letter topic is {@code rawTopic + ".dlq"}
 * @param aggregatedTopic  read-model changes relayed from the outbox
 * @param partitions       partitions of every pipeline topic (the DLQ mirrors its source)
 * @param replicas         replication factor (1 for a single local broker)
 * @param sendTimeout      bound on a synchronous publish (raw batches and relayed changes)
 * @param concurrency      consumers of {@code rawTopic} per instance
 * @param relayBatchSize   outbox rows per relay transaction
 * @param retryInitial     first back-off of a failed raw record (doubles for each further attempt)
 * @param retryMax         longest back-off of a transient failure, retried without limit; must stay below
 *                         {@code max.poll.interval.ms} (5 min) so the consumer keeps its partitions
 * @param otherAttempts    retries of an unclassified failure before it goes to the dead-letter topic
 */
@ConfigurationProperties("flights.pipeline")
public record PipelineProperties(Mode mode, String rawTopic, String aggregatedTopic, Integer partitions, Short replicas,
                                 Duration sendTimeout, Integer concurrency, Integer relayBatchSize,
                                 Duration retryInitial, Duration retryMax, Integer otherAttempts) {

    public enum Mode { KAFKA, IN_PROCESS }

    public PipelineProperties {
        mode = mode == null ? Mode.KAFKA : mode;
        rawTopic = rawTopic == null ? "flight.raw" : rawTopic;
        aggregatedTopic = aggregatedTopic == null ? "flight.aggregated" : aggregatedTopic;
        partitions = partitions == null ? 6 : partitions;
        replicas = replicas == null ? (short) 1 : replicas;
        sendTimeout = sendTimeout == null ? Duration.ofSeconds(10) : sendTimeout;
        concurrency = concurrency == null ? 3 : concurrency;
        relayBatchSize = relayBatchSize == null ? 500 : relayBatchSize;
        retryInitial = retryInitial == null ? Duration.ofSeconds(1) : retryInitial;
        retryMax = retryMax == null ? Duration.ofSeconds(30) : retryMax;
        otherAttempts = otherAttempts == null ? 3 : otherAttempts;
        if (retryMax.compareTo(Duration.ofMinutes(4)) > 0) {
            throw new IllegalArgumentException("retryMax must stay well below max.poll.interval.ms (5 min)");
        }
    }

    public String deadLetterTopic() {
        return rawTopic + ".dlq";
    }
}
