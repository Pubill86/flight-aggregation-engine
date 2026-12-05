package com.ota.flights.infrastructure.system;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.JobStatus;
import com.ota.flights.application.port.in.AggregateFlightsUseCase;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.SearchFlightsQuery;
import com.ota.flights.application.port.in.SearchFlightsUseCase;
import com.ota.flights.infrastructure.events.AggregationJobUpdatedEvent;
import com.ota.flights.infrastructure.messaging.OfferChangedEvent;
import com.ota.flights.infrastructure.messaging.RawOfferListener;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** The Kafka-less profile (ADR-0005): same engine, batches ingested in-process, changes as application events. */
@Testcontainers(disabledWithoutDocker = true)
// Both system ITs share the containers: a cached context would keep its scheduled relay draining the shared outbox.
@DirtiesContext
@SpringBootTest(properties = "flights.pipeline.mode=in-process")
@DisplayName("System: in-process pipeline")
class InProcessPipelineSystemIT {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        SystemContainers.register(registry, false);
    }

    @TestConfiguration
    static class Events {
        final List<Object> received = new CopyOnWriteArrayList<>();

        @EventListener
        void onChange(OfferChangedEvent event) {
            received.add(event);
        }

        @EventListener
        void onJob(AggregationJobUpdatedEvent event) {
            received.add(event);
        }
    }

    @Autowired AggregateFlightsUseCase aggregate;
    @Autowired SearchFlightsUseCase search;
    @Autowired ApplicationContext context;
    @Autowired Events events;

    @Test
    @DisplayName("no Kafka listener exists; a job's offers are searchable when it finishes; changes and job updates are events")
    void inProcess() {
        assertThat(context.getBeansOfType(RawOfferListener.class)).isEmpty();
        LocalDate day = LocalDate.of(2027, 1, 15);

        AggregationJob job = aggregate.start(new AggregationRequest(airport("MAD"), airport("JFK"), day));
        await().atMost(Duration.ofSeconds(30)).until(() -> aggregate.status(job.id()).orElseThrow().status().isFinal());

        assertThat(aggregate.status(job.id()).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(search.search(SearchFlightsQuery.route("MAD", "JFK", day)).items()).isNotEmpty();
        await().atMost(Duration.ofSeconds(10)).until(() -> events.received.stream().anyMatch(OfferChangedEvent.class::isInstance));
        assertThat(events.received).filteredOn(AggregationJobUpdatedEvent.class::isInstance)
                .extracting(e -> ((AggregationJobUpdatedEvent) e).job().status())
                .contains(JobStatus.PENDING, JobStatus.RUNNING, JobStatus.COMPLETED);
    }
}
