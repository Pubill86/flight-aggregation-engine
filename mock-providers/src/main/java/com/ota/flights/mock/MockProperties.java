package com.ota.flights.mock;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Set;

/**
 * @param providers         provider endpoints served by this instance
 * @param dirtyRate         share of itineraries that are deliberately invalid (dead leg / broken connection)
 * @param malformedLineRate share of Gamma CSV lines that are deliberately malformed
 */
@ConfigurationProperties("mock")
public record MockProperties(Set<String> providers, Faults faults, double dirtyRate, double malformedLineRate) {

    public record Faults(double errorRate, long latencyMinMs, long latencyMaxMs) {
    }
}
