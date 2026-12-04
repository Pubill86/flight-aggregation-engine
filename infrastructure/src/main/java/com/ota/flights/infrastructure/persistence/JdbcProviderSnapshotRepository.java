package com.ota.flights.infrastructure.persistence;

import com.ota.flights.application.port.out.ProviderSnapshotRepository;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.ProviderId;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

import static com.ota.flights.infrastructure.persistence.Sql.ts;

/**
 * Snapshot high-water mark per (provider, route) (ADR-0005 rev 3, issue 1). The upsert locks the mark's row even
 * when its condition fails, so batches of one provider and route are serialized until commit.
 */
public class JdbcProviderSnapshotRepository implements ProviderSnapshotRepository {

    private final JdbcClient jdbc;

    public JdbcProviderSnapshotRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public boolean advance(ProviderId provider, RouteKey route, Instant fetchedAt) {
        return jdbc.sql("""
                        INSERT INTO provider_route_snapshot (provider, origin, destination, departure_date, fetched_at)
                        VALUES (:provider, :origin, :destination, :date, :at)
                        ON CONFLICT (provider, origin, destination, departure_date) DO UPDATE
                            SET fetched_at = EXCLUDED.fetched_at
                            WHERE provider_route_snapshot.fetched_at <= EXCLUDED.fetched_at""")
                .param("provider", provider.value()).param("origin", route.origin().value())
                .param("destination", route.destination().value()).param("date", route.departureDate())
                .param("at", ts(fetchedAt))
                .update() == 1;
    }

    @Override
    public int deleteRoutesBefore(LocalDate date, int limit) {
        return jdbc.sql("""
                        DELETE FROM provider_route_snapshot WHERE (provider, origin, destination, departure_date) IN (
                            SELECT provider, origin, destination, departure_date FROM provider_route_snapshot
                            WHERE departure_date < :date LIMIT :limit)""")
                .param("date", date).param("limit", limit).update();
    }
}
