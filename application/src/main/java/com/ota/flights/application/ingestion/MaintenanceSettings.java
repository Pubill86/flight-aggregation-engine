package com.ota.flights.application.ingestion;

import java.time.Duration;
import java.util.Objects;

/**
 * @param pageSize            groups or rows per transaction (kept small so locks are held well below the 5 s
 *                            ingestion {@code lock_timeout})
 * @param maxPagesPerRun      bound on one run; the next scheduled run continues
 * @param abandonedAfter      a job still unfinished this long after creation is failed (longest queue wait, fan-out
 *                            deadline and a margin; computed by the infrastructure)
 * @param processedRetention  how long processed-event records are kept (longer than Kafka and DLQ retention)
 * @param jobRetention        how long finished jobs are kept
 */
public record MaintenanceSettings(int pageSize, int maxPagesPerRun, Duration abandonedAfter,
                                  Duration processedRetention, Duration jobRetention) {

    public MaintenanceSettings {
        Objects.requireNonNull(abandonedAfter, "abandonedAfter");
        Objects.requireNonNull(processedRetention, "processedRetention");
        Objects.requireNonNull(jobRetention, "jobRetention");
        if (pageSize <= 0 || maxPagesPerRun <= 0) {
            throw new IllegalArgumentException("pageSize and maxPagesPerRun must be positive");
        }
        if (!abandonedAfter.isPositive() || !processedRetention.isPositive() || !jobRetention.isPositive()) {
            throw new IllegalArgumentException("durations must be positive");
        }
    }

    public static MaintenanceSettings defaults() {
        return new MaintenanceSettings(100, 50, Duration.ofSeconds(72), Duration.ofDays(15), Duration.ofDays(7));
    }
}
