package com.ota.flights.application.port.in;

import com.ota.flights.application.job.AggregationJob;

import java.util.Optional;
import java.util.UUID;

/** Asynchronous multi-provider aggregation (POST /aggregation/search, GET /aggregation/{jobId}). */
public interface AggregateFlightsUseCase {

    /**
     * Creates a job and starts the provider fan-out in the background; returns immediately.
     *
     * @throws InvalidRequestException if origin equals destination or the date is in the past
     */
    AggregationJob start(AggregationRequest request);

    Optional<AggregationJob> status(UUID jobId);
}
