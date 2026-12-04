package com.ota.flights.application.port.in;

/**
 * Scheduled offer-lifecycle tasks (ADR-0005 rev 3). The infrastructure runs each under a cluster-wide lock so
 * only one instance executes a task at a time; every task is idempotent, paged and safe to interrupt.
 */
public interface MaintenanceUseCase {

    /** Deletes quotes not confirmed for longer than the maximum quote age and re-aggregates their groups. */
    MaintenanceResult expireStaleQuotes();

    /** Deletes departed groups (offers and their quotes, no change events) and stale snapshot marks. */
    MaintenanceResult purgeDeparted();

    /** Re-prices offers priced with an older rates version; skipped if a newer version was already applied. */
    MaintenanceResult repriceOutdatedGroups();

    /** Fails jobs that never reached a final state (process crash, failed final save). */
    MaintenanceResult failAbandonedJobs();

    /** Deletes processed-event records and finished jobs past their retention. */
    MaintenanceResult purgeHousekeeping();
}
