package com.ota.flights.infrastructure.observability;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.aggregation.AggregationStats;
import com.ota.flights.domain.validation.ViolationCode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Business metrics (spec §14)")
class FlightsMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final FlightsMetrics metrics = new FlightsMetrics(registry);
    private final OfferBatch batch = new OfferBatch(UUID.randomUUID(), null, ALPHA,
            new RouteKey(airport("MAD"), airport("BCN"), DAY), "c", List.of(), Instant.EPOCH);

    private double counter(String name, String... tags) {
        var counter = registry.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    @Nested
    @DisplayName("ingestion")
    class Ingestion {

        @Test
        @DisplayName("a processed batch counts its offers by stage and its rejections by reason")
        void processed() {
            var stats = new AggregationStats(10, 2, 3, 5, Map.of(ViolationCode.BROKEN_CONNECTION, 2L));
            metrics.ingested(batch, new IngestResult(IngestResult.Status.PROCESSED, stats, 5, 0, 0, 0, 0));

            assertThat(counter("flights.ingest.batches", "provider", "mock-alpha", "result", "processed")).isEqualTo(1);
            assertThat(counter("flights.ingest.offers", "provider", "mock-alpha", "stage", "received")).isEqualTo(10);
            assertThat(counter("flights.ingest.offers", "provider", "mock-alpha", "stage", "rejected")).isEqualTo(2);
            assertThat(counter("flights.ingest.offers", "provider", "mock-alpha", "stage", "deduplicated")).isEqualTo(3);
            assertThat(counter("flights.ingest.offers", "provider", "mock-alpha", "stage", "validated")).isEqualTo(8);
            assertThat(counter("flights.ingest.offers", "provider", "mock-alpha", "stage", "published")).isEqualTo(5);
            assertThat(counter("flights.ingest.rejections", "reason", "broken_connection")).isEqualTo(2);
        }

        @Test
        @DisplayName("a duplicate batch is counted as a batch, with no offers")
        void duplicate() {
            metrics.ingested(batch, IngestResult.duplicate());

            assertThat(counter("flights.ingest.batches", "result", "duplicate")).isEqualTo(1);
            assertThat(registry.find("flights.ingest.offers").counters()).isEmpty();
        }

        @Test
        @DisplayName("a stale batch is counted as a batch, with no offers")
        void stale() {
            metrics.ingested(batch, IngestResult.stale());

            assertThat(counter("flights.ingest.batches", "provider", "mock-alpha", "result", "stale")).isEqualTo(1);
            assertThat(registry.find("flights.ingest.offers").counters()).isEmpty();
        }

        @Test
        @DisplayName("a batch in progress elsewhere is not counted, since it will be consumed again")
        void inProgress() {
            metrics.ingested(batch, IngestResult.inProgress());

            assertThat(registry.find("flights.ingest.batches").counters()).isEmpty();
        }
    }

    @Nested
    @DisplayName("aggregation jobs")
    class Jobs {

        private final AggregationJob pending = AggregationJob.pending(UUID.randomUUID(),
                new AggregationRequest(airport("MAD"), airport("BCN"), DAY), Instant.EPOCH);

        @Test
        @DisplayName("a final job records its duration and one provider call per outcome, with its latency")
        void finished() {
            AggregationJob done = pending.running().finish(List.of(
                    ProviderOutcome.succeeded(ALPHA, 3, 0, Duration.ofMillis(200)),
                    ProviderOutcome.failed(BETA, Duration.ofMillis(50), "500")), Instant.EPOCH.plusSeconds(2));

            metrics.jobUpdated(done);

            var duration = registry.find("flights.aggregation.duration").tag("status", "partial").timer();
            assertThat(duration).isNotNull();
            assertThat(duration.totalTime(TimeUnit.SECONDS)).isEqualTo(2.0);
            var alpha = registry.find("flights.provider.calls").tags("provider", "mock-alpha", "outcome", "succeeded").timer();
            assertThat(alpha.count()).isEqualTo(1);
            assertThat(alpha.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(200.0);
            assertThat(registry.find("flights.provider.calls").tags("provider", "mock-beta", "outcome", "failed").timer().count())
                    .isEqualTo(1);
        }

        @Test
        @DisplayName("a job that is not final records nothing")
        void notFinal() {
            metrics.jobUpdated(pending);
            metrics.jobUpdated(pending.running());

            assertThat(registry.find("flights.aggregation.duration").timers()).isEmpty();
            assertThat(registry.find("flights.provider.calls").timers()).isEmpty();
        }

        @Test
        @DisplayName("a job refused for capacity is counted apart and has no provider calls")
        void rejected() {
            metrics.jobUpdated(pending.fail(AggregationJob.CAPACITY_EXHAUSTED, Instant.EPOCH));

            assertThat(counter("flights.aggregation.rejected")).isEqualTo(1);
            assertThat(registry.find("flights.aggregation.duration").timers()).isEmpty();
        }
    }

    @Test
    @DisplayName("dead letters are counted by failure class")
    void deadLetters() {
        metrics.deadLettered("NON_RETRYABLE");
        metrics.deadLettered("NON_RETRYABLE");

        assertThat(counter("flights.dlq.messages", "failure_class", "non_retryable")).isEqualTo(2);
    }

    @Test
    @DisplayName("search cache lookups are counted as hit, miss or error")
    void cache() {
        metrics.cacheLookup(FlightsMetrics.CacheResult.HIT);
        metrics.cacheLookup(FlightsMetrics.CacheResult.MISS);
        metrics.cacheLookup(FlightsMetrics.CacheResult.MISS);
        metrics.cacheLookup(FlightsMetrics.CacheResult.ERROR);

        assertThat(counter("flights.search.cache", "result", "hit")).isEqualTo(1);
        assertThat(counter("flights.search.cache", "result", "miss")).isEqualTo(2);
        assertThat(counter("flights.search.cache", "result", "error")).isEqualTo(1);
    }
}
