package com.ota.flights.infrastructure.messaging;

import com.ota.flights.infrastructure.persistence.PersistenceLocks;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Publishes unsent outbox rows in id order (ADR-0005 rev 3). One relay is active at a time: each run takes a
 * transaction-scoped advisory lock with {@code pg_try_advisory_xact_lock} and skips if another instance holds it.
 * Rows are marked sent only after the sink confirmed them, so a crash re-publishes a few rows (consumers
 * de-duplicate by change id) but never loses one. Changes of one offer are in id order because their
 * transactions are serialized by the group lock.
 */
public class OutboxRelay {

    private static final Logger LOG = Logger.getLogger(OutboxRelay.class.getName());

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final OfferChangeSink sink;
    private final int batchSize;

    public OutboxRelay(JdbcTemplate jdbc, TransactionTemplate transactions, OfferChangeSink sink, int batchSize) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.sink = Objects.requireNonNull(sink, "sink");
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
        this.batchSize = batchSize;
    }

    /** @return rows published by this run; -1 if another instance is the active relay */
    public int relayOnce() {
        Integer published = transactions.execute(status -> {
            Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?, ?)", Boolean.class,
                    PersistenceLocks.APPLICATION_LOCK_CLASS, PersistenceLocks.OUTBOX_RELAY);
            if (!Boolean.TRUE.equals(locked)) {
                return -1;
            }
            List<OutboxRecord> batch = jdbc.query(
                    "SELECT id, change_id, offer_id, payload FROM outbox_event WHERE sent_at IS NULL ORDER BY id LIMIT ?",
                    (rs, n) -> new OutboxRecord(rs.getLong("id"), rs.getObject("change_id", UUID.class),
                            rs.getObject("offer_id", UUID.class).toString(), rs.getString("payload")),
                    batchSize);
            if (batch.isEmpty()) {
                return 0;
            }
            sink.deliver(batch);
            jdbc.update("UPDATE outbox_event SET sent_at = now() WHERE id = ANY(?::bigint[])",
                    (Object) batch.stream().map(OutboxRecord::id).toArray(Long[]::new));
            return batch.size();
        });
        return published == null ? 0 : published;
    }

    /** Scheduled entry point: never throws, so a broken sink only delays delivery. */
    public void relay() {
        try {
            int published;
            do {
                published = relayOnce();
            } while (published == batchSize);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "outbox relay failed; unsent rows are retried on the next run", e);
        }
    }

    /** Deletes sent rows older than {@code retention}, in pages. */
    public int purgeSent(Duration retention, int pageSize, int maxPages) {
        int total = 0;
        for (int page = 0; page < maxPages; page++) {
            int deleted = jdbc.update("""
                    DELETE FROM outbox_event WHERE id IN (
                        SELECT id FROM outbox_event WHERE sent_at < now() - make_interval(secs => ?)
                        ORDER BY sent_at LIMIT ?)""", retention.toSeconds(), pageSize);
            total += deleted;
            if (deleted < pageSize) {
                break;
            }
        }
        return total;
    }
}
