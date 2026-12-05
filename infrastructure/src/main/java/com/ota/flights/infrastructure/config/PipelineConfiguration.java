package com.ota.flights.infrastructure.config;

import com.ota.flights.application.port.in.IngestFlightsUseCase;
import com.ota.flights.infrastructure.json.MalformedMessageException;
import com.ota.flights.infrastructure.messaging.AggregatedChangesListener;
import com.ota.flights.infrastructure.messaging.DeadLetterReplayer;
import com.ota.flights.infrastructure.observability.FlightsMetrics;
import com.ota.flights.infrastructure.messaging.DeliveryAttempts;
import com.ota.flights.infrastructure.messaging.FailureClassifier;
import com.ota.flights.infrastructure.messaging.InProcessOfferChangeSink;
import com.ota.flights.infrastructure.messaging.InProcessRawOfferPublisher;
import com.ota.flights.infrastructure.messaging.KafkaOfferChangeSink;
import com.ota.flights.infrastructure.messaging.KafkaRawOfferPublisher;
import com.ota.flights.infrastructure.messaging.MessageHeaders;
import com.ota.flights.infrastructure.messaging.OfferChangeSink;
import com.ota.flights.infrastructure.messaging.OutboxOfferChangeNotifier;
import com.ota.flights.infrastructure.messaging.OutboxRelay;
import com.ota.flights.infrastructure.messaging.PipelineProperties;
import com.ota.flights.infrastructure.messaging.RawOfferListener;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.ConsumerAwareRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.TopicPartitionOffset;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/** The ingestion pipeline (ADR-0005 rev 3): Kafka by default, or in-process with {@code flights.pipeline.mode=in-process}. */
@Configuration(proxyBeanMethods = false)
public class PipelineConfiguration {

    static final String MODE = "flights.pipeline.mode";

    @Bean
    OutboxOfferChangeNotifier offerChangeNotifier(JdbcTemplate jdbc) {
        return new OutboxOfferChangeNotifier(jdbc, UUID::randomUUID);
    }

    @Bean
    OutboxRelay outboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, OfferChangeSink sink,
                            PipelineProperties properties) {
        return new OutboxRelay(jdbc, new TransactionTemplate(transactionManager), sink, properties.relayBatchSize());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = MODE, havingValue = "kafka", matchIfMissing = true)
    static class KafkaPipeline {

        @Bean
        NewTopic rawTopic(PipelineProperties p) {
            return topic(p.rawTopic(), p, Duration.ofDays(7));
        }

        @Bean
        NewTopic rawDeadLetterTopic(PipelineProperties p) {
            return topic(p.deadLetterTopic(), p, Duration.ofDays(14));
        }

        @Bean
        NewTopic aggregatedTopic(PipelineProperties p) {
            return topic(p.aggregatedTopic(), p, Duration.ofDays(3));
        }

        @Bean
        KafkaRawOfferPublisher rawOfferPublisher(KafkaTemplate<String, String> kafka, PipelineProperties p) {
            return new KafkaRawOfferPublisher(kafka, p.rawTopic(), p.sendTimeout());
        }

        @Bean
        KafkaOfferChangeSink offerChangeSink(KafkaTemplate<String, String> kafka, PipelineProperties p) {
            return new KafkaOfferChangeSink(kafka, p.aggregatedTopic(), p.sendTimeout());
        }

        @Bean
        RawOfferListener rawOfferListener(IngestFlightsUseCase ingest) {
            return new RawOfferListener(ingest);
        }

        /** Feeds offer-change SSE streams on every instance: assigned partitions, from the end, never committing. */
        @Bean
        ConcurrentMessageListenerContainer<String, String> aggregatedChangesContainer(
                ConsumerFactory<String, String> consumers, ApplicationEventPublisher events, PipelineProperties p) {
            TopicPartitionOffset[] partitions = java.util.stream.IntStream.range(0, p.partitions())
                    .mapToObj(i -> new TopicPartitionOffset(p.aggregatedTopic(), i, TopicPartitionOffset.SeekPosition.END))
                    .toArray(TopicPartitionOffset[]::new);
            var properties = new ContainerProperties(partitions);
            properties.setGroupId("flights-sse-" + UUID.randomUUID());
            properties.setAckMode(ContainerProperties.AckMode.MANUAL);
            properties.setMessageListener(new AggregatedChangesListener(events));
            return new ConcurrentMessageListenerContainer<>(consumers, properties);
        }

        @Bean
        DeadLetterReplayer deadLetterReplayer(ConsumerFactory<String, String> consumers, KafkaTemplate<String, String> kafka,
                                              java.time.Clock clock,
                                              PipelineProperties p) {
            return new DeadLetterReplayer(consumers, kafka, p, clock);
        }

        @Bean
        ConcurrentKafkaListenerContainerFactory<String, String> rawOfferContainerFactory(
                ConsumerFactory<String, String> consumers, KafkaTemplate<String, String> kafka, PipelineProperties p,
                FlightsMetrics metrics) {
            var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
            factory.setConsumerFactory(consumers);
            factory.setConcurrency(p.concurrency());
            factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL);
            factory.getContainerProperties().setDeliveryAttemptHeader(true);
            factory.setCommonErrorHandler(errorHandler(kafka, p, metrics::deadLettered));
            return factory;
        }

        /** DLQ on the source partition; back-off chosen by error class (ADR-0005 rev 3). */
        static DefaultErrorHandler errorHandler(KafkaTemplate<String, String> kafka, PipelineProperties p) {
            return errorHandler(kafka, p, failureClass -> {
            });
        }

        /** @param onDeadLetter called with the failure class of each record published to the DLQ */
        static DefaultErrorHandler errorHandler(KafkaTemplate<String, String> kafka, PipelineProperties p,
                                                java.util.function.Consumer<String> onDeadLetter) {
            var recoverer = new DeadLetterPublishingRecoverer(kafka,
                    (record, e) -> new TopicPartition(p.deadLetterTopic(), record.partition()));
            var attempts = new DeliveryAttempts();
            recoverer.setHeadersFunction((record, e) -> new RecordHeaders(new RecordHeader[]{
                    header(MessageHeaders.FAILURE_CLASS, FailureClassifier.classify(e).name()),
                    header(MessageHeaders.DELIVERY_ATTEMPTS, String.valueOf(attempts.of(record)))}));
            // Consumer-aware, so the dead letter keeps its consumer-group header.
            ConsumerAwareRecordRecoverer counted = (record, consumer, e) -> {
                recoverer.accept(record, consumer, e);
                onDeadLetter.accept(FailureClassifier.classify(e).name());
            };
            var handler = new DefaultErrorHandler(counted, otherBackOff(p));
            handler.setRetryListeners(attempts);
            handler.addNotRetryableExceptions(MalformedMessageException.class);
            handler.setBackOffFunction((record, e) -> switch (FailureClassifier.classify(e)) {
                case NON_RETRYABLE -> new FixedBackOff(0, 0);
                case TRANSIENT -> transientBackOff(p);
                case OTHER -> otherBackOff(p);
            });
            return handler;
        }

        private static RecordHeader header(String name, String value) {
            return new RecordHeader(name, value.getBytes(StandardCharsets.UTF_8));
        }

        static BackOff transientBackOff(PipelineProperties p) {
            var backOff = new ExponentialBackOff(p.retryInitial().toMillis(), 2.0);
            backOff.setMaxInterval(p.retryMax().toMillis());
            return backOff; // no elapsed-time or attempt limit: the partition waits for the infrastructure
        }

        static BackOff otherBackOff(PipelineProperties p) {
            var backOff = new ExponentialBackOffWithMaxRetries(p.otherAttempts());
            backOff.setInitialInterval(p.retryInitial().toMillis());
            backOff.setMultiplier(2.0);
            backOff.setMaxInterval(p.retryMax().toMillis());
            return backOff;
        }

        /**
         * One size budget end to end: a batch carries at most what a provider body may hold (16 MiB, the WebClient
         * cap), and {@code spring.kafka.producer.properties.max.request.size} matches it. A larger batch fails to
         * publish, which marks that provider FAILED in the job instead of losing it silently.
         */
        static final int MAX_RECORD_BYTES = 16 * 1024 * 1024;

        private static NewTopic topic(String name, PipelineProperties p, Duration retention) {
            return TopicBuilder.name(name).partitions(p.partitions()).replicas(p.replicas())
                    .config("retention.ms", String.valueOf(retention.toMillis()))
                    .config("max.message.bytes", String.valueOf(MAX_RECORD_BYTES)).build();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = MODE, havingValue = "in-process")
    static class InProcessPipeline {

        @Bean
        InProcessRawOfferPublisher rawOfferPublisher(IngestFlightsUseCase ingest) {
            return new InProcessRawOfferPublisher(ingest);
        }

        @Bean
        InProcessOfferChangeSink offerChangeSink(ApplicationEventPublisher events) {
            return new InProcessOfferChangeSink(events);
        }
    }
}
