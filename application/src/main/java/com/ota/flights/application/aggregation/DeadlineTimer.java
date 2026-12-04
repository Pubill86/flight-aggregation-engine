package com.ota.flights.application.aggregation;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Source of the fan-out deadline: a future that completes when {@code duration} has elapsed. Injected so tests
 * can expire the deadline deterministically instead of waiting on the wall clock (phase-3 entry criterion #3).
 */
@FunctionalInterface
public interface DeadlineTimer {

    CompletableFuture<Void> after(Duration duration);

    /** Wall-clock timer backed by {@link CompletableFuture#delayedExecutor}. */
    static DeadlineTimer system() {
        return duration -> {
            CompletableFuture<Void> expired = new CompletableFuture<>();
            CompletableFuture.delayedExecutor(duration.toNanos(), TimeUnit.NANOSECONDS).execute(() -> expired.complete(null));
            return expired;
        };
    }
}
