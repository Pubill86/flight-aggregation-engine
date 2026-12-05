package com.ota.flights.mock.faults;

import com.ota.flights.mock.MockProperties;
import org.springframework.stereotype.Component;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;

/** Artificial latency and HTTP 500s, changeable at runtime through {@code PUT /admin/faults}. */
@Component
public class FaultInjector {

    public record Settings(double errorRate, long latencyMinMs, long latencyMaxMs) {

        public Settings {
            if (errorRate < 0 || errorRate > 1) {
                throw new IllegalArgumentException("errorRate must be within [0, 1]");
            }
            if (latencyMinMs < 0 || latencyMaxMs < latencyMinMs || latencyMaxMs > 60_000) {
                throw new IllegalArgumentException("latency must satisfy 0 <= min <= max <= 60000 ms");
            }
        }
    }

    /** Thrown to make the provider answer HTTP 500. */
    public static final class InjectedFailure extends RuntimeException {
        InjectedFailure() {
            super("injected provider failure");
        }
    }

    private final AtomicReference<Settings> settings;

    public FaultInjector(MockProperties properties) {
        var f = properties.faults();
        this.settings = new AtomicReference<>(new Settings(f.errorRate(), f.latencyMinMs(), f.latencyMaxMs()));
    }

    public Settings settings() {
        return settings.get();
    }

    public void update(Settings next) {
        settings.set(next);
    }

    /** Sleeps a random latency, then fails with the configured probability. */
    public void apply() {
        Settings s = settings.get();
        long latency = s.latencyMinMs() == s.latencyMaxMs() ? s.latencyMinMs()
                : ThreadLocalRandom.current().nextLong(s.latencyMinMs(), s.latencyMaxMs() + 1);
        if (latency > 0) {
            try {
                Thread.sleep(latency);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (ThreadLocalRandom.current().nextDouble() < s.errorRate()) {
            throw new InjectedFailure();
        }
    }
}
