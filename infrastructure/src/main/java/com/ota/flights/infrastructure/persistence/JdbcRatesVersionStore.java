package com.ota.flights.infrastructure.persistence;

import com.ota.flights.application.port.out.RatesVersionStore;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Objects;

/** Highest rates version ever configured: raising is atomic and never lowers it (ADR-0005 rev 3, issue 3). */
public class JdbcRatesVersionStore implements RatesVersionStore {

    private final JdbcClient jdbc;

    public JdbcRatesVersionStore(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public long raiseTo(long version) {
        if (version < 0) {
            throw new IllegalArgumentException("version must not be negative: " + version);
        }
        return jdbc.sql("""
                        INSERT INTO rates_version (id, version) VALUES (1, :version)
                        ON CONFLICT (id) DO UPDATE SET version = GREATEST(rates_version.version, EXCLUDED.version)
                        RETURNING version""")
                .param("version", version).query(Long.class).single();
    }
}
