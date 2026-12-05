package com.ota.flights.infrastructure;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Composition root: adapters around the application layer (ADR-0001). */
@SpringBootApplication
@ConfigurationPropertiesScan
public class FlightAggregationApplication {

    public static void main(String[] args) {
        SpringApplication.run(FlightAggregationApplication.class, args);
    }
}
