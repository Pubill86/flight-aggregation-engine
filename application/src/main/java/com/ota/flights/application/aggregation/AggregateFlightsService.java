package com.ota.flights.application.aggregation;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.AggregateFlightsUseCase;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.AggregationJobNotifier;
import com.ota.flights.application.port.out.AggregationJobRepository;
import com.ota.flights.application.port.out.ProviderQuery;
import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.application.port.out.RawOfferPublisher;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Starts an aggregation job and runs the provider fan-out on a bounded executor, publishing each provider's
 * offers as an {@link OfferBatch} for idempotent ingestion (ADR-0005, ADR-0007).
 */
public final class AggregateFlightsService implements AggregateFlightsUseCase {

    private static final Logger LOG = Logger.getLogger(AggregateFlightsService.class.getName());

    private final ProviderFanOut fanOut;
    private final AggregationJobRepository jobs;
    private final RawOfferPublisher publisher;
    private final AggregationJobNotifier notifier;
    private final Executor executor;
    private final Clock clock;
    private final Supplier<UUID> ids;

    public AggregateFlightsService(ProviderFanOut fanOut, AggregationJobRepository jobs, RawOfferPublisher publisher,
                                   AggregationJobNotifier notifier, Executor executor, Clock clock, Supplier<UUID> ids) {
        this.fanOut = Objects.requireNonNull(fanOut, "fanOut");
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.notifier = Objects.requireNonNull(notifier, "notifier");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ids = Objects.requireNonNull(ids, "ids");
    }

    @Override
    public AggregationJob start(AggregationRequest request) {
        validate(request);
        AggregationJob job = AggregationJob.pending(ids.get(), request, clock.instant());
        record(job);
        try {
            executor.execute(() -> run(job));
        } catch (RejectedExecutionException e) {
            AggregationJob rejected = job.fail("aggregation capacity exhausted, retry later", clock.instant());
            record(rejected);
            return rejected;
        }
        return jobs.findById(job.id()).orElse(job);
    }

    @Override
    public Optional<AggregationJob> status(UUID jobId) {
        return jobs.findById(Objects.requireNonNull(jobId, "jobId"));
    }

    private void run(AggregationJob pending) {
        AggregationJob running = pending.running();
        try {
            record(running);
            var request = running.request();
            FanOutResult result = fanOut.fetch(new ProviderQuery(request.origin(), request.destination(), request.departureDate()));
            List<ProviderOutcome> outcomes = publish(running, result);
            record(running.finish(outcomes, clock.instant()));
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "aggregation job " + running.id() + " failed unexpectedly", e);
            try {
                record(running.fail("internal error: " + e.getClass().getSimpleName(), clock.instant()));
            } catch (RuntimeException recordFailure) {
                // The job stays RUNNING; the stale-job sweeper (phase 3) fails it after the deadline.
                LOG.log(Level.SEVERE, "could not record failure of job " + running.id(), recordFailure);
            }
        }
    }

    /** Publishes each successful, non-empty response; a provider whose batch cannot be handed over is FAILED. */
    private List<ProviderOutcome> publish(AggregationJob job, FanOutResult result) {
        Map<com.ota.flights.domain.model.ProviderId, ProviderOutcome> outcomes = new LinkedHashMap<>();
        result.outcomes().forEach(o -> outcomes.put(o.provider(), o));
        for (var entry : result.responses().entrySet()) {
            ProviderResponse response = entry.getValue();
            if (response.offers().isEmpty()) {
                continue;
            }
            var batch = new OfferBatch(ids.get(), job.id(), entry.getKey(), job.id().toString(), response.offers(),
                    clock.instant());
            try {
                publisher.publish(batch);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "could not publish batch of " + entry.getKey() + " for job " + job.id(), e);
                ProviderOutcome previous = outcomes.get(entry.getKey());
                outcomes.put(entry.getKey(), ProviderOutcome.failed(entry.getKey(), previous.latency(),
                        "publish failed: " + e.getMessage()));
            }
        }
        return new ArrayList<>(outcomes.values());
    }

    /** Persists the job and notifies subscribers; notification is best effort. */
    private void record(AggregationJob job) {
        jobs.save(job);
        try {
            notifier.jobUpdated(job);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "could not notify subscribers of job " + job.id(), e);
        }
    }

    private void validate(AggregationRequest request) {
        Objects.requireNonNull(request, "request");
        Map<String, String> errors = new LinkedHashMap<>();
        if (request.origin().equals(request.destination())) {
            errors.put("destination", "must differ from origin");
        }
        LocalDate today = LocalDate.now(clock);
        if (request.departureDate().isBefore(today.minusDays(1))) { // tolerate time-zone skew of one day
            errors.put("departureDate", "must not be in the past");
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
    }
}
