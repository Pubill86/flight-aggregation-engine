package com.ota.flights.infrastructure.observability;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.domain.aggregation.AggregationStats;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * Business metrics of the pipeline (spec §14). Tag values are bounded: provider ids, statuses, stages, violation codes
 * and failure classes, never route or offer ids.
 *
 * <ul>
 *   <li>{@code flights.ingest.batches} by provider and result; {@code flights.ingest.offers} by provider and stage
 *       (received, rejected, validated, deduplicated, published); {@code flights.ingest.rejections} by reason.</li>
 *   <li>{@code flights.aggregation.duration} by final status; {@code flights.aggregation.rejected} for capacity
 *       refusals; {@code flights.provider.calls} with each provider's latency by outcome, whose counts give the
 *       provider error rate.</li>
 *   <li>{@code flights.dlq.messages} by failure class; {@code flights.search.cache} by result.</li>
 * </ul>
 */
public final class FlightsMetrics {

    public enum CacheResult { HIT, MISS, ERROR }

    private final MeterRegistry registry;

    public FlightsMetrics(MeterRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /** Records one consumed batch. A batch that is still in progress elsewhere is not counted: it will come back. */
    public void ingested(OfferBatch batch, IngestResult result) {
        if (result.status() == IngestResult.Status.IN_PROGRESS) {
            return;
        }
        String provider = batch.provider().value();
        registry.counter("flights.ingest.batches", "provider", provider, "result", tag(result.status())).increment();
        AggregationStats stats = result.stats();
        if (stats == null) {
            return;
        }
        offers(provider, "received", stats.received());
        offers(provider, "rejected", stats.rejected());
        offers(provider, "validated", stats.received() - stats.rejected());
        offers(provider, "deduplicated", stats.duplicatesCollapsed());
        offers(provider, "published", stats.published());
        stats.rejectionsByReason().forEach((reason, count) ->
                registry.counter("flights.ingest.rejections", "reason", tag(reason)).increment(count));
    }

    /** Records a job when it reaches a final status; earlier updates are ignored. */
    public void jobUpdated(AggregationJob job) {
        if (!job.status().isFinal()) {
            return;
        }
        if (job.rejectedForCapacity()) {
            registry.counter("flights.aggregation.rejected").increment();
            return;
        }
        Timer.builder("flights.aggregation.duration").description("Aggregation job time from request to final status")
                .tag("status", tag(job.status())).register(registry)
                .record(Duration.between(job.createdAt(), job.completedAt()));
        for (ProviderOutcome outcome : job.outcomes()) {
            Timer.builder("flights.provider.calls").description("Provider calls of aggregation jobs, retries included")
                    .tags("provider", outcome.provider().value(), "outcome", tag(outcome.status())).register(registry)
                    .record(outcome.latency());
        }
    }

    public void deadLettered(String failureClass) {
        registry.counter("flights.dlq.messages", "failure_class", tag(failureClass)).increment();
    }

    public void cacheLookup(CacheResult result) {
        registry.counter("flights.search.cache", "result", tag(result)).increment();
    }

    private void offers(String provider, String stage, long count) {
        Counter.builder("flights.ingest.offers").tags("provider", provider, "stage", stage).register(registry)
                .increment(count);
    }

    private static String tag(Object value) {
        return value.toString().toLowerCase(Locale.ROOT);
    }
}
