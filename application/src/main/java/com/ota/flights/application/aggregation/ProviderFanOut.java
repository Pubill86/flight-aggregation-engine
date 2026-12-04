package com.ota.flights.application.aggregation;

import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.out.FlightProviderPort;
import com.ota.flights.application.port.out.ProviderQuery;
import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.domain.model.ProviderId;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.LongSupplier;

/**
 * Queries every provider concurrently and waits until all have answered or the overall deadline expires
 * (ADR-0007). One slow or failing provider never blocks or fails the others: it gets a FAILED or TIMED_OUT
 * outcome and its pending call is cancelled. Blocks the calling thread for at most the deadline.
 */
public final class ProviderFanOut {

    private final List<FlightProviderPort> providers;
    private final Duration deadline;
    private final DeadlineTimer timer;
    private final LongSupplier nanoTime;

    public ProviderFanOut(List<FlightProviderPort> providers, Duration deadline) {
        this(providers, deadline, DeadlineTimer.system(), System::nanoTime);
    }

    /**
     * @param timer    completes a future when the deadline has elapsed
     * @param nanoTime monotonic ticker used to measure per-provider latency
     */
    public ProviderFanOut(List<FlightProviderPort> providers, Duration deadline, DeadlineTimer timer, LongSupplier nanoTime) {
        this.providers = List.copyOf(Objects.requireNonNull(providers, "providers"));
        this.deadline = Objects.requireNonNull(deadline, "deadline");
        this.timer = Objects.requireNonNull(timer, "timer");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        if (this.providers.isEmpty()) {
            throw new IllegalArgumentException("at least one provider is required");
        }
        var ids = new HashSet<ProviderId>();
        this.providers.forEach(p -> {
            if (!ids.add(p.id())) {
                throw new IllegalArgumentException("duplicate provider id " + p.id());
            }
        });
        if (!deadline.isPositive()) {
            throw new IllegalArgumentException("deadline must be positive");
        }
    }

    public Duration deadline() {
        return deadline;
    }

    public FanOutResult fetch(ProviderQuery query) {
        Objects.requireNonNull(query, "query");
        long start = nanoTime.getAsLong();
        Map<FlightProviderPort, CompletableFuture<ProviderResponse>> calls = new LinkedHashMap<>();
        Map<FlightProviderPort, Long> finishedAt = new ConcurrentHashMap<>();
        for (FlightProviderPort provider : providers) {
            CompletableFuture<ProviderResponse> call = invoke(provider, query);
            call.whenComplete((r, e) -> finishedAt.put(provider, nanoTime.getAsLong()));
            calls.put(provider, call);
        }

        awaitAllOrDeadline(calls.values());

        List<ProviderOutcome> outcomes = new ArrayList<>(providers.size());
        Map<ProviderId, ProviderResponse> responses = new LinkedHashMap<>();
        long end = nanoTime.getAsLong();
        for (var entry : calls.entrySet()) {
            ProviderId id = entry.getKey().id();
            CompletableFuture<ProviderResponse> call = entry.getValue();
            if (!call.isDone()) {
                call.cancel(true);
                outcomes.add(ProviderOutcome.timedOut(id, Duration.ofNanos(end - start)));
                continue;
            }
            Duration latency = Duration.ofNanos(finishedAt.getOrDefault(entry.getKey(), end) - start);
            if (call.isCompletedExceptionally()) {
                outcomes.add(ProviderOutcome.failed(id, latency, describe(call)));
            } else {
                ProviderResponse response = call.join();
                responses.put(id, response);
                outcomes.add(ProviderOutcome.succeeded(id, response.offers().size(), response.malformedRecords(), latency));
            }
        }
        return new FanOutResult(outcomes, responses);
    }

    private static CompletableFuture<ProviderResponse> invoke(FlightProviderPort provider, ProviderQuery query) {
        try {
            CompletableFuture<ProviderResponse> call = provider.search(query);
            return call != null ? call
                    : CompletableFuture.failedFuture(new IllegalStateException("adapter returned no future"));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private void awaitAllOrDeadline(Iterable<CompletableFuture<ProviderResponse>> calls) {
        List<CompletableFuture<ProviderResponse>> list = new ArrayList<>();
        calls.forEach(list::add);
        // exceptionally(): a failed provider must not end the wait early - only "all done" or the deadline do
        CompletableFuture<Void> allDone = CompletableFuture.allOf(list.stream()
                .map(c -> c.exceptionally(e -> null)).toArray(CompletableFuture[]::new));
        try {
            CompletableFuture.anyOf(allDone, timer.after(deadline)).get();
        } catch (ExecutionException e) {
            // cannot happen (both futures complete normally); outcomes are evaluated per provider anyway
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String describe(CompletableFuture<ProviderResponse> call) {
        try {
            call.join();
            return "unknown";
        } catch (CompletionException | CancellationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
    }
}
