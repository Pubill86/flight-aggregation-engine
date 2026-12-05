package com.ota.flights.infrastructure.scheduling;

import com.ota.flights.application.port.in.MaintenanceResult;
import com.ota.flights.application.port.in.MaintenanceUseCase;
import com.ota.flights.infrastructure.messaging.OutboxRelay;
import com.ota.flights.infrastructure.persistence.PersistenceLocks;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Runs the maintenance tasks (ADR-0005 rev 3) on one instance at a time: the run holds a session-level advisory
 * lock on a dedicated connection; other instances skip. Each task pages its own transactions, and one failing
 * task does not stop the others. Re-pricing runs at the first run (startup) and then every {@code repriceEvery}.
 */
public class MaintenanceRunner {

    private static final Logger LOG = Logger.getLogger(MaintenanceRunner.class.getName());

    private final MaintenanceUseCase maintenance;
    private final OutboxRelay outbox;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Duration repriceEvery;
    private final Duration outboxRetention;
    private Instant lastReprice;

    public MaintenanceRunner(MaintenanceUseCase maintenance, OutboxRelay outbox, JdbcTemplate jdbc, Clock clock,
                             Duration repriceEvery, Duration outboxRetention) {
        this.maintenance = Objects.requireNonNull(maintenance, "maintenance");
        this.outbox = Objects.requireNonNull(outbox, "outbox");
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.repriceEvery = Objects.requireNonNull(repriceEvery, "repriceEvery");
        this.outboxRetention = Objects.requireNonNull(outboxRetention, "outboxRetention");
    }

    /** @return false if another instance is running maintenance */
    public synchronized boolean runOnce() {
        Boolean ran = jdbc.execute((ConnectionCallback<Boolean>) connection -> {
            try (PreparedStatement lock = connection.prepareStatement("SELECT pg_try_advisory_lock(?, ?)")) {
                lock.setInt(1, PersistenceLocks.APPLICATION_LOCK_CLASS);
                lock.setInt(2, PersistenceLocks.MAINTENANCE);
                try (ResultSet rs = lock.executeQuery()) {
                    if (!rs.next() || !rs.getBoolean(1)) {
                        return false;
                    }
                }
            }
            try {
                runTasks();
                return true;
            } finally {
                try (PreparedStatement unlock = connection.prepareStatement("SELECT pg_advisory_unlock(?, ?)")) {
                    unlock.setInt(1, PersistenceLocks.APPLICATION_LOCK_CLASS);
                    unlock.setInt(2, PersistenceLocks.MAINTENANCE);
                    unlock.execute();
                }
            }
        });
        return Boolean.TRUE.equals(ran);
    }

    private void runTasks() {
        task("expireStaleQuotes", maintenance::expireStaleQuotes);
        task("purgeDeparted", maintenance::purgeDeparted);
        Instant now = clock.instant();
        if (lastReprice == null || !now.isBefore(lastReprice.plus(repriceEvery))) {
            task("repriceOutdatedGroups", maintenance::repriceOutdatedGroups);
            lastReprice = now;
        }
        task("failAbandonedJobs", maintenance::failAbandonedJobs);
        task("purgeHousekeeping", maintenance::purgeHousekeeping);
        try {
            int purged = outbox.purgeSent(outboxRetention, 500, 50);
            if (purged > 0) {
                LOG.info(() -> "maintenance purgeSentOutbox: " + purged + " rows");
            }
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "maintenance task purgeSentOutbox failed", e);
        }
    }

    private static void task(String name, Supplier<MaintenanceResult> task) {
        try {
            MaintenanceResult result = task.get();
            if (result.affected() > 0 || result.skipped()) {
                LOG.info(() -> "maintenance " + name + ": " + result);
            }
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "maintenance task " + name + " failed; retried next run", e);
        }
    }
}
