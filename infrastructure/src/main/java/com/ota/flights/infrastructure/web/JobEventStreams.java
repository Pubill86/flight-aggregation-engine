package com.ota.flights.infrastructure.web;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.JobStatus;
import com.ota.flights.application.port.in.AggregateFlightsUseCase;
import com.ota.flights.infrastructure.events.AggregationJobUpdatedEvent;
import com.ota.flights.infrastructure.web.ApiModel.JobDto;
import org.springframework.context.event.EventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * {@code job} streams (ADR-0008). A stream registers first, then sends the job's current state, and from then on
 * only forward transitions (PENDING, RUNNING, final); it completes after the final state. Transitions arrive as local
 * events from the instance running the job and, for every instance, through {@link #pollOpenJobs()}.
 */
public class JobEventStreams {

    static final String EVENT = "job";
    private static final Logger LOG = Logger.getLogger(JobEventStreams.class.getName());

    private final SseHub hub;
    private final AggregateFlightsUseCase jobs;

    public JobEventStreams(SseHub hub, AggregateFlightsUseCase jobs) {
        this.hub = Objects.requireNonNull(hub, "hub");
        this.jobs = Objects.requireNonNull(jobs, "jobs");
    }

    /** @throws ApiExceptionHandler.NotFoundException if the job does not exist (checked before the stream opens) */
    public SseEmitter subscribe(UUID jobId) {
        if (jobs.status(jobId).isEmpty()) {
            throw new ApiExceptionHandler.NotFoundException("no job " + jobId);
        }
        SseHub.Stream stream = hub.open(new JobTopic(jobId));
        try {
            jobs.status(jobId).ifPresent(job -> forward(stream, job));
        } catch (RuntimeException e) {
            stream.close(); // the request fails, so the slot must be freed
            throw e;
        }
        return stream.emitter();
    }

    @EventListener
    public void on(AggregationJobUpdatedEvent event) {
        try {
            deliver(event.job());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "could not deliver a job update", e);
        }
    }

    /** Re-reads the job of every open stream; scheduled every {@code flights.web.job-poll-interval}. */
    public void pollOpenJobs() {
        // One read per job, however many streams follow it.
        Map<UUID, List<SseHub.Stream>> byJob = hub.streams(topic -> topic instanceof JobTopic).stream()
                .collect(Collectors.groupingBy(stream -> ((JobTopic) stream.topic()).jobId()));
        byJob.forEach((jobId, followers) -> {
            try {
                Optional<AggregationJob> job = jobs.status(jobId);
                job.ifPresent(j -> followers.forEach(stream -> forward(stream, j)));
            } catch (RuntimeException e) {
                LOG.log(Level.FINE, "could not re-read a streamed job", e);
            }
        });
    }

    private void deliver(AggregationJob job) {
        JobTopic topic = new JobTopic(job.id());
        hub.streams(topic::equals).forEach(stream -> forward(stream, job));
    }

    /** Sends the job if it moves the stream forward; completes the stream on a final state. */
    private static void forward(SseHub.Stream stream, AggregationJob job) {
        int rank = rank(job.status());
        // Check and enqueue under one lock, so two threads cannot enqueue states out of order.
        synchronized (stream) {
            if (rank <= stream.lastRank) {
                return;
            }
            stream.lastRank = rank;
            stream.send(EVENT, job.id() + ":" + job.status(), JobDto.of(job));
            if (job.status().isFinal()) {
                stream.complete();
            }
        }
    }

    private static int rank(JobStatus status) {
        return switch (status) {
            case PENDING -> 0;
            case RUNNING -> 1;
            case COMPLETED, PARTIAL, FAILED -> 2;
        };
    }

    record JobTopic(UUID jobId) {
    }
}
