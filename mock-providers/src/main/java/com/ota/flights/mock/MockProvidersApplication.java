package com.ota.flights.mock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Simulated GDS providers. Contracts: docs/providers/README.md. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MockProvidersApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockProvidersApplication.class, args);
    }
}
