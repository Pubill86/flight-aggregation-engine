package com.ota.flights.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * @param lockTimeout bound on lock waits inside a unit of work (ADR-0007); a timeout rolls back and redelivers
 */
@ConfigurationProperties("flights.persistence")
public record PersistenceProperties(Duration lockTimeout) {

    public PersistenceProperties {
        if (lockTimeout == null) {
            lockTimeout = Duration.ofSeconds(5);
        }
    }
}
