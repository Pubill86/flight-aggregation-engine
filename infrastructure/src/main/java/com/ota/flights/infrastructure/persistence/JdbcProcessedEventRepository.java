package com.ota.flights.infrastructure.persistence;

import com.ota.flights.application.port.out.ProcessedEventRepository;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import static com.ota.flights.infrastructure.persistence.Sql.ts;

/**
 * Durable idempotency record (ADR-0007). {@link #record} is a plain insert: a concurrent duplicate fails on the
 * primary key, which rolls back the duplicate's whole transaction.
 */
public class JdbcProcessedEventRepository implements ProcessedEventRepository {

    private final JdbcClient jdbc;

    public JdbcProcessedEventRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public boolean exists(UUID eventId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM processed_event WHERE event_id = :id)")
                .param("id", eventId).query(Boolean.class).single();
    }

    @Override
    public void record(UUID eventId, Instant processedAt) {
        jdbc.sql("INSERT INTO processed_event (event_id, processed_at) VALUES (:id, :at)")
                .param("id", eventId).param("at", ts(processedAt)).update();
    }

    @Override
    public int deleteRecordedBefore(Instant before, int limit) {
        return jdbc.sql("""
                        DELETE FROM processed_event WHERE event_id IN (
                            SELECT event_id FROM processed_event WHERE processed_at < :before
                            ORDER BY processed_at LIMIT :limit)""")
                .param("before", ts(before)).param("limit", limit).update();
    }
}
