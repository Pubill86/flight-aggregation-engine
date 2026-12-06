package com.ota.flights.infrastructure.system;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.JobStatus;
import com.ota.flights.application.port.in.AggregateFlightsUseCase;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.in.SearchFlightsQuery;
import com.ota.flights.application.port.in.SearchFlightsUseCase;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.infrastructure.json.JsonCodec;
import com.ota.flights.application.Fixtures;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.infrastructure.messaging.DeadLetterReplayer;
import com.ota.flights.infrastructure.messaging.KafkaRawOfferPublisher;
import com.ota.flights.infrastructure.messaging.MessageHeaders;
import com.ota.flights.infrastructure.messaging.PipelineProperties;
import com.ota.flights.infrastructure.provider.ProviderClients;
import com.ota.flights.infrastructure.scheduling.MaintenanceRunner;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The whole engine on real infrastructure (Phase 3): provider adapters → flight.raw → ingestion → PostgreSQL →
 * outbox → flight.aggregated, with dead letters and replay. Needs Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
// Both system ITs share the containers: a cached context would keep its scheduled relay draining the shared outbox.
@DirtiesContext
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("System: Kafka pipeline")
class KafkaPipelineSystemIT {

    static final LocalDate DAY = LocalDate.of(2027, 1, 15);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        SystemContainers.register(registry, true);
    }

    @Autowired AggregateFlightsUseCase aggregate;
    @Autowired SearchFlightsUseCase search;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired PipelineProperties pipeline;
    @Autowired DeadLetterReplayer replayer;
    @Autowired MaintenanceRunner maintenance;
    @Autowired KafkaRawOfferPublisher publisher;
    @Autowired org.springframework.kafka.config.KafkaListenerEndpointRegistry listeners;
    @Autowired JdbcTemplate jdbc;
    @Autowired ChangeEvents changeEvents;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    /** Offer changes raised on this instance from flight.aggregated (ADR-0008: feeds the SSE streams). */
    @org.springframework.boot.test.context.TestConfiguration
    static class ChangeEvents {
        final List<com.ota.flights.infrastructure.messaging.OfferChangedEvent> received =
                new java.util.concurrent.CopyOnWriteArrayList<>();

        @org.springframework.context.event.EventListener
        void on(com.ota.flights.infrastructure.messaging.OfferChangedEvent event) {
            received.add(event);
        }
    }

    private SearchPage madJfk() {
        return search.search(SearchFlightsQuery.route("MAD", "JFK", DAY));
    }

    private Optional<FlightOffer> offerFor(SearchPage page, String providerOfferId) {
        return page.items().stream().filter(o -> o.selectedOffer().providerOfferId().equals(providerOfferId)).findFirst();
    }

    @Test
    @Order(1)
    @DisplayName("a job fans out to the three providers; their batches are ingested, de-duplicated, priced and searchable")
    void aggregationEndToEnd() {
        AggregationJob job = aggregate.start(new AggregationRequest(airport("MAD"), airport("JFK"), DAY));

        await().atMost(Duration.ofSeconds(30)).until(() -> aggregate.status(job.id()).orElseThrow().status().isFinal());
        AggregationJob done = aggregate.status(job.id()).orElseThrow();
        assertThat(done.status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(done.outcomes()).hasSize(3).allSatisfy(o -> assertThat(o.succeeded()).isTrue());
        assertThat(done.offersReceived()).isEqualTo(5); // Alpha 2, Beta 1, Gamma 2
        assertThat(done.outcomes()).extracting(o -> o.malformedRecords()).containsExactlyInAnyOrder(3, 1, 2);

        // Alpha's ALPHA-7f3a9c and Gamma's G-55102 are the same journey and fare: one offer, Gamma cheaper
        await().atMost(Duration.ofSeconds(30)).until(() -> madJfk().items().size() == 4);
        SearchPage page = madJfk();
        FlightOffer shared = offerFor(page, "G-55102").orElseThrow();
        assertThat(shared.offerCount()).isEqualTo(2);
        assertThat(shared.selectedOffer().provider()).isEqualTo(ProviderClients.GAMMA);
        assertThat(offerFor(page, "ALPHA-7f3a9c")).isEmpty();
        assertThat(page.items()).allSatisfy(o -> assertThat(o.finalPrice().currency().getCurrencyCode()).isEqualTo("EUR"));
        assertThat(offerFor(page, "BETA-000123").orElseThrow().basePrice().amount())
                .as("448.10 USD at 0.92, rounded to cents (ADR-0003)").isEqualByComparingTo("412.25");
    }

    @Test
    @Order(2)
    @DisplayName("the outbox relays every read-model change to flight.aggregated, keyed by offer id")
    void changesRelayed() {
        List<ConsumerRecord<String, String>> records = readAll(pipeline.aggregatedTopic(), 4);

        assertThat(records).hasSizeGreaterThanOrEqualTo(4);
        assertThat(records).allSatisfy(r -> {
            JsonCodec.PublishedChange change = JsonCodec.offerChange(r.value());
            assertThat(r.key()).isEqualTo(change.change().id().toString());
            assertThat(change.change().route()).isEqualTo(new RouteKey(airport("MAD"), airport("JFK"), DAY));
            assertThat(header(r, MessageHeaders.CHANGE_ID)).isEqualTo(change.changeId().toString());
        });
        assertThat(records).extracting(r -> JsonCodec.offerChange(r.value()).change().type())
                .contains(OfferChange.Type.CREATED);
        java.util.Set<java.util.UUID> relayed = records.stream()
                .map(r -> JsonCodec.offerChange(r.value()).changeId()).collect(java.util.stream.Collectors.toSet());
        await().atMost(Duration.ofSeconds(10)).alias("every instance re-raises flight.aggregated for its SSE streams")
                .until(() -> changeEvents.received.stream().map(e -> e.change().changeId()).toList().containsAll(relayed));
        await().atMost(Duration.ofSeconds(10)).until(() ->
                jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE sent_at IS NULL", Integer.class) == 0);
    }

    @Test
    @Order(3)
    @DisplayName("a redelivered batch changes nothing (processed_event), and a newer cheaper snapshot is visible at once (cache evicted)")
    void redeliveryAndCacheEviction() throws Exception {
        SearchPage before = madJfk(); // cached now
        FlightOffer beta = offerFor(before, "BETA-000123").orElseThrow();
        int outboxRows = jdbc.queryForObject("SELECT count(*) FROM outbox_event", Integer.class);

        OfferBatch cheaper = new OfferBatch(UUID.randomUUID(), null, ProviderClients.BETA,
                RouteKey.of(beta), "system-test", List.of(new com.ota.flights.domain.model.ProviderOffer(
                ProviderClients.BETA, "BETA-000123", beta.itinerary(), beta.selectedOffer().fare(),
                com.ota.flights.application.Fixtures.usd("100.00"))), Instant.now());
        send(pipeline.rawTopic(), cheaper);
        send(pipeline.rawTopic(), cheaper); // redelivery of the same event

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(
                offerFor(madJfk(), "BETA-000123").orElseThrow().basePrice().amount()).isEqualByComparingTo("92.000"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_event WHERE event_id = ?", Integer.class,
                cheaper.eventId())).isEqualTo(1);
        await("one UPDATED change, not two").during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5)).until(() ->
                jdbc.queryForObject("SELECT count(*) FROM outbox_event", Integer.class) == outboxRows + 1);
    }

    @Test
    @Order(4)
    @DisplayName("an undecodable record goes to flight.raw.dlq at once, with diagnostics, and the partition keeps flowing")
    void poisonMessage() throws Exception {
        String key = "MAD-JFK-2027-01-15";
        var poison = new ProducerRecord<>(pipeline.rawTopic(), key, "{not json");
        poison.headers().add(MessageHeaders.EVENT_ID, "poison-1".getBytes(StandardCharsets.UTF_8));
        kafka.send(poison).get(10, TimeUnit.SECONDS);

        ConsumerRecord<String, String> dead = readAll(pipeline.deadLetterTopic(), 1).stream()
                .filter(r -> "poison-1".equals(header(r, MessageHeaders.EVENT_ID))).findFirst().orElseThrow();
        assertThat(dead.value()).isEqualTo("{not json");
        assertThat(dead.key()).isEqualTo(key);
        assertThat(header(dead, MessageHeaders.FAILURE_CLASS)).isEqualTo("NON_RETRYABLE");
        assertThat(header(dead, MessageHeaders.DELIVERY_ATTEMPTS)).isEqualTo("1");
        assertThat(header(dead, "kafka_dlt-exception-fqcn")).isNotBlank();
        assertThat(header(dead, "kafka_dlt-original-topic")).isEqualTo(pipeline.rawTopic());
        assertThat(header(dead, "kafka_dlt-original-offset")).isNotBlank();
        assertThat(header(dead, "kafka_dlt-original-consumer-group"))
                .as("the configured spring.kafka.consumer.group-id, not the listener id").isEqualTo("flights-ingestion");
        // the counter is raised after the dead letter is sent, so it can lag the record by a moment
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                meters.find("flights.dlq.messages").tag("failure_class", "non_retryable").counters())
                .anySatisfy(c -> assertThat(c.count()).isGreaterThanOrEqualTo(1)));
        assertThat(meters.find("kafka.consumer.fetch.manager.records.lag.max").meters())
                .as("consumer lag is exposed by the Kafka client metrics").isNotEmpty();

        // the same partition still processes later batches
        OfferBatch next = new OfferBatch(UUID.randomUUID(), null, ProviderClients.ALPHA,
                new RouteKey(airport("MAD"), airport("JFK"), DAY), "after-poison", List.of(), Instant.now());
        send(pipeline.rawTopic(), next);
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.queryForObject(
                "SELECT count(*) FROM processed_event WHERE event_id = ?", Integer.class, next.eventId()) == 1);
    }

    @Test
    @Order(5)
    @DisplayName("a dead letter is replayed to flight.raw unchanged (same event id) and then ingested")
    void replay() throws Exception {
        OfferBatch lost = new OfferBatch(UUID.randomUUID(), null, ProviderClients.GAMMA,
                new RouteKey(airport("BCN"), airport("LHR"), DAY), "replay-test", List.of(), Instant.now());
        var deadLetter = new ProducerRecord<>(pipeline.deadLetterTopic(), 0, lost.route().asKey(), JsonCodec.offerBatch(lost));
        deadLetter.headers().add(MessageHeaders.EVENT_ID, lost.eventId().toString().getBytes(StandardCharsets.UTF_8));
        deadLetter.headers().add("kafka_dlt-exception-fqcn", "java.lang.IllegalStateException".getBytes(StandardCharsets.UTF_8));
        long offset = kafka.send(deadLetter).get(10, TimeUnit.SECONDS).getRecordMetadata().offset();

        assertThat(replayer.replay(0, offset)).map(DeadLetterReplayer.Replayed::eventId)
                .contains(lost.eventId().toString());

        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.queryForObject(
                "SELECT count(*) FROM processed_event WHERE event_id = ?", Integer.class, lost.eventId()) == 1);
        assertThat(replayer.replay(0, offset + 1_000)).as("no record there").isEmpty();
    }

    @Test
    @Order(6)
    @DisplayName("maintenance runs under its advisory lock and completes")
    void maintenance() {
        assertThat(maintenance.runOnce()).isTrue();
        Integer rates = jdbc.queryForObject("SELECT version FROM rates_version", Integer.class);
        assertThat(rates).isEqualTo(1);
    }

    @Test
    @Order(7)
    @DisplayName("a batch larger than Kafka's 1 MB default is published and ingested (one 16 MiB budget end to end)")
    void largeBatch() {
        List<ProviderOffer> offers = IntStream.range(0, 6_000).mapToObj(i -> Fixtures.offer(ProviderClients.ALPHA,
                "BIG-" + i, Fixtures.madBcn("IB", String.valueOf(1 + i), i % 600), Fixtures.usd("50.00"))).toList();
        OfferBatch big = new OfferBatch(UUID.randomUUID(), null, ProviderClients.ALPHA,
                new RouteKey(airport("MAD"), airport("BCN"), DAY), "large-batch", offers, Instant.now());
        assertThat(JsonCodec.offerBatch(big).length()).as("serialized size").isGreaterThan(1_100_000);

        publisher.publish(big);

        await().atMost(Duration.ofSeconds(60)).until(() -> jdbc.queryForObject(
                "SELECT count(*) FROM processed_event WHERE event_id = ?", Integer.class, big.eventId()) == 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_offer WHERE provider_offer_id LIKE 'BIG-%'",
                Integer.class)).isEqualTo(6_000);
    }

    @Test
    @Order(8)
    @DisplayName("a consumer restart resumes from the last acknowledged offset: batches sent while it was down are ingested once")
    void consumerRestart() throws Exception {
        var container = listeners.getListenerContainer("raw-offers");
        container.stop();
        await().atMost(Duration.ofSeconds(30)).until(() -> !container.isRunning());
        OfferBatch whileDown = new OfferBatch(UUID.randomUUID(), null, ProviderClients.BETA,
                new RouteKey(airport("BCN"), airport("MAD"), DAY), "restart-test", List.of(), Instant.now());
        send(pipeline.rawTopic(), whileDown);
        send(pipeline.rawTopic(), whileDown); // and its redelivery, as after a crash between commit and ack

        container.start();

        await().atMost(Duration.ofSeconds(60)).until(() -> jdbc.queryForObject(
                "SELECT count(*) FROM processed_event WHERE event_id = ?", Integer.class, whileDown.eventId()) == 1);
        await("no second application").during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).until(() ->
                jdbc.queryForObject("SELECT count(*) FROM processed_event WHERE event_id = ?", Integer.class,
                        whileDown.eventId()) == 1);
    }

    private void send(String topic, OfferBatch batch) throws Exception {
        var record = new ProducerRecord<>(topic, batch.route().asKey(), JsonCodec.offerBatch(batch));
        record.headers().add(MessageHeaders.EVENT_ID, batch.eventId().toString().getBytes(StandardCharsets.UTF_8));
        kafka.send(record).get(10, TimeUnit.SECONDS);
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        var header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    /** Reads the topic from the beginning until at least {@code atLeast} records arrived (or 30 s passed). */
    private static List<ConsumerRecord<String, String>> readAll(String topic, int atLeast) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, SystemContainers.KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "system-test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        try (var consumer = new KafkaConsumer<String, String>(config)) {
            consumer.subscribe(List.of(topic));
            await(topic).pollInSameThread().atMost(Duration.ofSeconds(30)).pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(10))
                    .until(() -> {
                        consumer.poll(Duration.ofMillis(500)).forEach(records::add);
                        return records.size() >= atLeast;
                    });
            consumer.poll(Duration.ofMillis(500)).forEach(records::add); // drain what is already there
        }
        return records;
    }
}
