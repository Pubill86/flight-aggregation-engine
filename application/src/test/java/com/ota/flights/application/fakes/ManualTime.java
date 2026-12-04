package com.ota.flights.application.fakes;

import com.ota.flights.application.aggregation.DeadlineTimer;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

/**
 * Deterministic time for the fan-out: asking for a deadline advances the ticker by that duration and returns an
 * already expired timer. Providers that have not completed by then are TIMED_OUT, with no real waiting.
 */
public final class ManualTime implements DeadlineTimer, LongSupplier {

    private long nanos = 1_000_000_000L;

    @Override
    public CompletableFuture<Void> after(Duration duration) {
        nanos += duration.toNanos();
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public long getAsLong() {
        return nanos;
    }
}
