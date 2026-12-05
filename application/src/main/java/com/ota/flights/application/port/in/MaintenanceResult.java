package com.ota.flights.application.port.in;

/**
 * @param affected rows or groups the task acted on
 * @param changes  offer changes published (created, updated, removed)
 * @param pages    transactions executed
 * @param skipped  {@code true} if the task decided not to run (e.g. outdated rates on this instance)
 */
public record MaintenanceResult(int affected, int changes, int pages, boolean skipped) {

    public MaintenanceResult {
        if (affected < 0 || changes < 0 || pages < 0) {
            throw new IllegalArgumentException("counters must not be negative");
        }
    }

    public static MaintenanceResult skippedRun() {
        return new MaintenanceResult(0, 0, 0, true);
    }
}
