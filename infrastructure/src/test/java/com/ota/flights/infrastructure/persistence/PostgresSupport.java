package com.ota.flights.infrastructure.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;

/**
 * One PostgreSQL container per test JVM, migrated with the production Flyway scripts. Tests call
 * {@link #reset()} to start from empty tables.
 */
public final class PostgresSupport {

    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    private static HikariDataSource dataSource;

    private PostgresSupport() {
    }

    public static synchronized HikariDataSource dataSource() {
        if (dataSource == null) {
            POSTGRES.start();
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl(POSTGRES.getJdbcUrl());
            config.setUsername(POSTGRES.getUsername());
            config.setPassword(POSTGRES.getPassword());
            config.setMaximumPoolSize(10);
            dataSource = new HikariDataSource(config);
            Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        }
        return dataSource;
    }

    public static JdbcTemplate template() {
        return new JdbcTemplate(dataSource());
    }

    public static JdbcClient client() {
        return JdbcClient.create(dataSource());
    }

    public static SpringUnitOfWork unitOfWork(Duration lockTimeout) {
        return new SpringUnitOfWork(new DataSourceTransactionManager(dataSource()), template(), lockTimeout);
    }

    public static void reset() {
        template().execute("TRUNCATE provider_offer, flight_offer, processed_event, provider_route_snapshot, "
                + "aggregation_job, rates_version, outbox_event");
    }
}
