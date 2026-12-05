package com.ota.flights.application.port.out;

import com.ota.flights.application.job.AggregationJob;

/** Pushes job progress to interested clients (SSE). Best effort: failures must not fail the job. */
public interface AggregationJobNotifier {

    void jobUpdated(AggregationJob job);
}
