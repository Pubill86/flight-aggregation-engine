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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Queries every provider concurrently and waits until all have answered or the overall deadline expires
 * (ADR-0007). One slow or failing provider never blocks or fails the others: it gets a FAILED or TIMED_OUT
 * outcome and its pending call is cancelled. Blocks the calling thread for at most the deadline.
 */
public final class ProviderFanOut {

    private final List<FlightProviderPort> providers;
    private final Duration deadline;

    public ProviderFanOut(List<FlightProviderPort> providers, Duration deadline) {
        this.providers = List.copyOf(Objects.requireNonNull(providers, "providers"));
        this.deadline = Objects.requireNonNull(deadline, "deadline");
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

    public FanOutResult fetch(ProviderQuery query) {
        Objects.requireNonNull(query, "query");
        long start = System.nanoTime();
        Map<FlightProviderPort, CompletableFuture<ProviderResponse>> calls = new LinkedHashMap<>();
        Map<FlightProviderPort, Long> finishedAt = new java.util.concurrent.ConcurrentHashMap<>();
        for (FlightProviderPort provider : providers) {
            CompletableFuture<ProviderResponse> call = invoke(provider, query);
            call.whenComplete((r, e) -> finishedAt.put(provider, System.nanoTime()));
            calls.put(provider, call);
        }

        awaitAll(calls.values(), start);

        List<ProviderOutcome> outcomes = new ArrayList<>(providers.size());
        Map<ProviderId, ProviderResponse> responses = new LinkedHashMap<>();
        for (var entry : calls.entrySet()) {
            ProviderId id = entry.getKey().id();
            CompletableFuture<ProviderResponse> call = entry.getValue();
            Duration latency = Duration.ofNanos(finishedAt.getOrDefault(entry.getKey(), System.nanoTime()) - start);
            if (!call.isDone()) {
                call.cancel(true);
                outcomes.add(ProviderOutcome.timedOut(id, latency));
            } else if (call.isCompletedExceptionally()) {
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

    private void awaitAll(Iterable<CompletableFuture<ProviderResponse>> calls, long startNanos) {
        List<CompletableFuture<ProviderResponse>> list = new ArrayList<>();
        calls.forEach(list::add);
        long remaining = deadline.toNanos() - (System.nanoTime() - startNanos);
        try {
            CompletableFuture.allOf(list.toArray(CompletableFuture[]::new)).get(Math.max(remaining, 0), TimeUnit.NANOSECONDS);
        } catch (TimeoutException | ExecutionException e) {
            // expected: a provider is slow (TimeoutException) or failed (ExecutionException); handled per provider
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String describe(CompletableFuture<ProviderResponse> call) {
        try {
            call.join();
            return "unknown";
        } catch (CompletionException | java.util.concurrent.CancellationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
    }
}
