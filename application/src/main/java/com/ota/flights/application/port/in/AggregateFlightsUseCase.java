package com.ota.flights.application.port.in;

import com.ota.flights.application.job.AggregationJob;

import java.util.Optional;
import java.util.UUID;

/**
 * Asynchronous multi-provider aggregation ({@code POST /api/v1/aggregation/search},
 * {@code GET /api/v1/aggregation/{jobId}}).
 */
public interface AggregateFlightsUseCase {

    /**
     * Creates a job and starts the provider fan-out in the background; returns immediately.
     *
     * @throws InvalidRequestException if origin equals destination, or the departure date is before yesterday
     *         (one day of tolerance for time-zone skew)
     */
    AggregationJob start(AggregationRequest request);

    Optional<AggregationJob> status(UUID jobId);
}
