package com.ota.flights.infrastructure.system;

import com.ota.flights.infrastructure.provider.ProviderPayloads;
import com.ota.flights.infrastructure.provider.StubProviderServer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Real PostgreSQL, Redis and Kafka, started once per test JVM and shared by the system tests, plus a provider stub
 * answering the documented formats (docs/providers/README.md) for MAD-JFK on 2027-01-15. Each registration (one per
 * test class) gets its own database and Redis logical database: the classes ingest the same data, and a read model
 * left behind by one would turn the next one's changes into no-ops.
 */
final class SystemContainers {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"));
    static final StubProviderServer PROVIDERS = providers();
    private static final AtomicInteger REGISTRATIONS = new AtomicInteger();

    private SystemContainers() {
    }

    private static StubProviderServer providers() {
        try {
            return new StubProviderServer()
                    .route("/alpha/flights", StubProviderServer.ok("application/json", ProviderPayloads.ALPHA))
                    .route("/beta/availability", StubProviderServer.ok("application/xml", ProviderPayloads.BETA))
                    .route("/gamma/search", StubProviderServer.ok("text/csv", ProviderPayloads.GAMMA));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static synchronized void register(DynamicPropertyRegistry registry, boolean withKafka) {
        POSTGRES.start();
        REDIS.start();
        int n = REGISTRATIONS.incrementAndGet();
        String database = createDatabase("system_" + n);
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":"
                + POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + database);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.database", () -> n % 16);
        if (withKafka) {
            KAFKA.start();
            registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        }
        registry.add("flights.providers.alpha", PROVIDERS::url);
        registry.add("flights.providers.beta", PROVIDERS::url);
        registry.add("flights.providers.gamma", PROVIDERS::url);
        registry.add("flights.cursor-secret", () -> "system-test-cursor-secret-0123456789abcdef");
        registry.add("flights.scheduling.relay-interval", () -> "100ms");
        registry.add("flights.scheduling.maintenance-initial-delay", () -> "1h");
    }

    private static String createDatabase(String name) {
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
            return name;
        } catch (SQLException e) {
            throw new IllegalStateException("cannot create database " + name, e);
        }
    }
}
