package com.ota.flights.infrastructure.persistence;

import com.ota.flights.infrastructure.json.JsonCodec;
import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.JobStatus;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.out.AggregationJobRepository;
import com.ota.flights.domain.model.AirportCode;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static com.ota.flights.infrastructure.persistence.Sql.instant;
import static com.ota.flights.infrastructure.persistence.Sql.ts;

/** Aggregation jobs; transitions are compare-and-set on "not yet finished" (ADR-0005 rev 3, issue 6). */
public class JdbcAggregationJobRepository implements AggregationJobRepository {

    private static final String UPSERT = """
            INSERT INTO aggregation_job (id, origin, destination, departure_date, status, outcomes, failure_reason,
                created_at, completed_at)
            VALUES (:id, :origin, :destination, :date, :status, :outcomes::jsonb, :reason, :created, :completed)
            ON CONFLICT (id) DO UPDATE SET status = EXCLUDED.status, outcomes = EXCLUDED.outcomes,
                failure_reason = EXCLUDED.failure_reason, completed_at = EXCLUDED.completed_at""";

    private static final RowMapper<AggregationJob> JOB = (rs, n) -> new AggregationJob(
            rs.getObject("id", UUID.class),
            new AggregationRequest(new AirportCode(rs.getString("origin")), new AirportCode(rs.getString("destination")),
                    rs.getObject("departure_date", LocalDate.class)),
            JobStatus.valueOf(rs.getString("status")),
            JsonCodec.outcomes(rs.getString("outcomes")),
            rs.getString("failure_reason"),
            instant(rs, "created_at"),
            instant(rs, "completed_at"));

    private final JdbcClient jdbc;

    public JdbcAggregationJobRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public void save(AggregationJob job) {
        bind(UPSERT, job).update();
    }

    @Override
    public boolean saveIfUnfinished(AggregationJob job) {
        return bind(UPSERT + " WHERE aggregation_job.completed_at IS NULL", job).update() == 1;
    }

    @Override
    public Optional<AggregationJob> findById(UUID id) {
        return jdbc.sql("SELECT * FROM aggregation_job WHERE id = :id").param("id", id).query(JOB).optional();
    }

    @Override
    public List<AggregationJob> findUnfinishedCreatedBefore(Instant before, int limit) {
        return jdbc.sql("SELECT * FROM aggregation_job WHERE completed_at IS NULL AND created_at < :before "
                        + "ORDER BY created_at LIMIT :limit")
                .param("before", ts(before)).param("limit", limit).query(JOB).list();
    }

    @Override
    public int deleteFinishedBefore(Instant before, int limit) {
        return jdbc.sql("""
                        DELETE FROM aggregation_job WHERE id IN (
                            SELECT id FROM aggregation_job WHERE completed_at IS NOT NULL AND completed_at < :before
                            ORDER BY completed_at LIMIT :limit)""")
                .param("before", ts(before)).param("limit", limit).update();
    }

    private JdbcClient.StatementSpec bind(String sql, AggregationJob job) {
        var request = job.request();
        return jdbc.sql(sql)
                .param("id", job.id())
                .param("origin", request.origin().value())
                .param("destination", request.destination().value())
                .param("date", request.departureDate())
                .param("status", job.status().name())
                .param("outcomes", JsonCodec.outcomes(job.outcomes()))
                .param("reason", job.failureReason())
                .param("created", ts(job.createdAt()))
                .param("completed", job.completedAt() == null ? null : ts(job.completedAt()));
    }
}
