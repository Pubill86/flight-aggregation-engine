package com.ota.flights.application.job;

import com.ota.flights.domain.model.ProviderId;

import java.time.Duration;
import java.util.Objects;

/**
 * What happened when one provider was asked.
 *
 * @param error {@code null} when succeeded
 */
public record ProviderOutcome(ProviderId provider, Status status, int offers, int malformedRecords,
                              Duration latency, String error) {

    public enum Status { SUCCEEDED, FAILED, TIMED_OUT }

    public ProviderOutcome {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(latency, "latency");
        if (offers < 0 || malformedRecords < 0) {
            throw new IllegalArgumentException("counters must not be negative");
        }
        if ((status == Status.SUCCEEDED) != (error == null)) {
            throw new IllegalArgumentException("an error message is present exactly when the provider did not succeed");
        }
    }

    public static ProviderOutcome succeeded(ProviderId provider, int offers, int malformed, Duration latency) {
        return new ProviderOutcome(provider, Status.SUCCEEDED, offers, malformed, latency, null);
    }

    public static ProviderOutcome failed(ProviderId provider, Duration latency, String error) {
        return new ProviderOutcome(provider, Status.FAILED, 0, 0, latency, error);
    }

    public static ProviderOutcome timedOut(ProviderId provider, Duration latency) {
        return new ProviderOutcome(provider, Status.TIMED_OUT, 0, 0, latency, "no answer within the aggregation deadline");
    }

    public boolean succeeded() {
        return status == Status.SUCCEEDED;
    }
}
