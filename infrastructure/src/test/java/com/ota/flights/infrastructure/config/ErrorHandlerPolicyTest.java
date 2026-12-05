package com.ota.flights.infrastructure.config;

import com.ota.flights.infrastructure.json.MalformedMessageException;
import com.ota.flights.infrastructure.messaging.MessageHeaders;
import com.ota.flights.infrastructure.messaging.PipelineProperties;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.Cluster;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.mock.MockProducerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The raw-record error handler as wired for the container: retries per error class, then the DLQ (ADR-0005 rev 3). */
@DisplayName("Raw record error handler: retries per error class, then the dead-letter topic")
class ErrorHandlerPolicyTest {

    private final PipelineProperties p = new PipelineProperties(null, null, null, null, null, null, null, null,
            Duration.ofMillis(1), Duration.ofMillis(4), null);
    private final MockProducer<String, String> producer =
            new MockProducer<>(dlqCluster(), true, null, new StringSerializer(), new StringSerializer());
    private final DefaultErrorHandler handler =
            PipelineConfiguration.KafkaPipeline.errorHandler(new KafkaTemplate<>(new MockProducerFactory<>(() -> producer)), p);
    private final ConsumerRecord<String, String> record = new ConsumerRecord<>("flight.raw", 4, 42L, "MAD-JFK-2027-01-15", "{}");
    @SuppressWarnings("unchecked")
    private final Consumer<String, String> consumer = mock(Consumer.class);
    private final MessageListenerContainer container = mock(MessageListenerContainer.class);

    {
        when(container.isRunning()).thenReturn(true);
        List<PartitionInfo> dlq = dlqCluster().partitionsForTopic("flight.raw.dlq");
        when(consumer.partitionsFor(org.mockito.ArgumentMatchers.eq("flight.raw.dlq"))).thenReturn(dlq);
        when(consumer.partitionsFor(org.mockito.ArgumentMatchers.eq("flight.raw.dlq"),
                org.mockito.ArgumentMatchers.any(Duration.class))).thenReturn(dlq);
    }

    /** Broker metadata with a 6-partition DLQ: the recoverer only targets partitions that exist. */
    private static Cluster dlqCluster() {
        Node node = new Node(0, "localhost", 9092);
        List<PartitionInfo> partitions = IntStream.range(0, 6)
                .mapToObj(i -> new PartitionInfo("flight.raw.dlq", i, node, new Node[]{node}, new Node[]{node})).toList();
        return new Cluster("test", List.of(node), partitions, Set.of(), Set.of());
    }

    /** Fails the record until it is dead-lettered (or {@code max} deliveries); returns the number of deliveries. */
    private int deliverFailing(Exception failure, int max) {
        for (int delivery = 1; delivery <= max; delivery++) {
            try {
                handler.handleRemaining(failure, List.of(record), consumer, container);
                return delivery; // recovered: dead-lettered
            } catch (RuntimeException seekAndRetry) {
                // not recovered: the container re-seeks and delivers it again
            }
        }
        return -1;
    }

    private static String header(ProducerRecord<String, String> r, String name) {
        var h = r.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("an unexpected failure is retried 3 times, then dead-lettered on the same partition with its attempt count")
    void otherFailure() {
        assertThat(deliverFailing(new IllegalStateException("bug"), 10)).isEqualTo(4);

        assertThat(producer.history()).singleElement().satisfies(dead -> {
            assertThat(dead.topic()).isEqualTo("flight.raw.dlq");
            assertThat(dead.partition()).isEqualTo(4);
            assertThat(dead.key()).isEqualTo(record.key());
            assertThat(header(dead, MessageHeaders.FAILURE_CLASS)).isEqualTo("OTHER");
            assertThat(header(dead, MessageHeaders.DELIVERY_ATTEMPTS)).isEqualTo("4");
            assertThat(header(dead, "kafka_dlt-exception-fqcn")).isEqualTo(IllegalStateException.class.getName());
        });
    }

    @Test
    @DisplayName("a malformed record is dead-lettered on its first delivery")
    void nonRetryable() {
        assertThat(deliverFailing(new MalformedMessageException("bad json", null), 10)).isEqualTo(1);

        assertThat(producer.history()).singleElement().satisfies(dead -> {
            assertThat(header(dead, MessageHeaders.FAILURE_CLASS)).isEqualTo("NON_RETRYABLE");
            assertThat(header(dead, MessageHeaders.DELIVERY_ATTEMPTS)).isEqualTo("1");
        });
    }

    @Test
    @DisplayName("a transient infrastructure failure is never dead-lettered: the partition waits")
    void transientFailure() {
        assertThat(deliverFailing(new TransientDataAccessResourceException("db down"), 50)).isEqualTo(-1);

        assertThat(producer.history()).isEmpty();
    }
}
