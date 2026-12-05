package com.ota.flights.infrastructure.events;

import com.ota.flights.application.job.AggregationJob;

import java.util.Objects;

public record AggregationJobUpdatedEvent(AggregationJob job) {

    public AggregationJobUpdatedEvent {
        Objects.requireNonNull(job, "job");
    }
}
