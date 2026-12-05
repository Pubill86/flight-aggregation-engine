package com.ota.flights.application.job;

public enum JobStatus {
    PENDING,
    RUNNING,
    /** Every provider answered. */
    COMPLETED,
    /** At least one provider answered, at least one did not: partial results. */
    PARTIAL,
    /** No provider answered, or the job could not run. */
    FAILED;

    public boolean isFinal() {
        return this == COMPLETED || this == PARTIAL || this == FAILED;
    }
}
