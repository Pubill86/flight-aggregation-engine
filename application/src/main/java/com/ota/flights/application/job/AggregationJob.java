package com.ota.flights.application.job;

import com.ota.flights.application.port.in.AggregationRequest;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable snapshot of an aggregation job. Transitions: PENDING -> RUNNING -> COMPLETED | PARTIAL | FAILED,
 * or PENDING -> FAILED when the job cannot be scheduled.
 *
 * @param failureReason {@code null} unless the job failed before or outside the provider calls
 * @param completedAt   {@code null} until the status is final
 */
public record AggregationJob(UUID id, AggregationRequest request, JobStatus status, List<ProviderOutcome> outcomes,
                             String failureReason, Instant createdAt, Instant completedAt) {

    /** Failure reason of a job the executor could not accept; clients should retry later. */
    public static final String NO_PROVIDER_ANSWERED = "no provider answered";
    public static final String CAPACITY_EXHAUSTED = "aggregation capacity exhausted, retry later";

    public AggregationJob {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        outcomes = List.copyOf(Objects.requireNonNull(outcomes, "outcomes"));
        if (status.isFinal() != (completedAt != null)) {
            throw new IllegalArgumentException("completedAt is set exactly when the status is final");
        }
    }

    public static AggregationJob pending(UUID id, AggregationRequest request, Instant now) {
        return new AggregationJob(id, request, JobStatus.PENDING, List.of(), null, now, null);
    }

    public AggregationJob running() {
        requireStatus(JobStatus.PENDING);
        return new AggregationJob(id, request, JobStatus.RUNNING, List.of(), null, createdAt, null);
    }

    /** Final status derived from the outcomes: all succeeded = COMPLETED, some = PARTIAL, none = FAILED. */
    public AggregationJob finish(Collection<ProviderOutcome> results, Instant now) {
        requireStatus(JobStatus.RUNNING);
        long ok = results.stream().filter(ProviderOutcome::succeeded).count();
        JobStatus finalStatus = ok == 0 ? JobStatus.FAILED : ok == results.size() ? JobStatus.COMPLETED : JobStatus.PARTIAL;
        String reason = finalStatus == JobStatus.FAILED ? NO_PROVIDER_ANSWERED : null;
        return new AggregationJob(id, request, finalStatus, List.copyOf(results), reason, createdAt, now);
    }

    public AggregationJob fail(String reason, Instant now) {
        if (status.isFinal()) {
            throw new IllegalStateException("job " + id + " is already " + status);
        }
        return new AggregationJob(id, request, JobStatus.FAILED, outcomes, Objects.requireNonNull(reason, "reason"),
                createdAt, now);
    }

    /** True for a job that failed because the executor was full, before any provider was called. */
    public boolean rejectedForCapacity() {
        return status == JobStatus.FAILED && CAPACITY_EXHAUSTED.equals(failureReason);
    }

    public int offersReceived() {
        return outcomes.stream().mapToInt(ProviderOutcome::offers).sum();
    }

    private void requireStatus(JobStatus expected) {
        if (status != expected) {
            throw new IllegalStateException("job " + id + " is " + status + ", expected " + expected);
        }
    }
}
