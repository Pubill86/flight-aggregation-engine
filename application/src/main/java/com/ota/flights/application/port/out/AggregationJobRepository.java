package com.ota.flights.application.port.out;

import com.ota.flights.application.job.AggregationJob;

import java.util.Optional;
import java.util.UUID;

public interface AggregationJobRepository {

    void save(AggregationJob job);

    Optional<AggregationJob> findById(UUID id);
}
