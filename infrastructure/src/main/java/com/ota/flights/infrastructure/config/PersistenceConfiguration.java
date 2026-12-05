package com.ota.flights.infrastructure.config;

import com.ota.flights.infrastructure.persistence.JdbcAggregationJobRepository;
import com.ota.flights.infrastructure.persistence.JdbcFlightOfferRepository;
import com.ota.flights.infrastructure.persistence.JdbcProcessedEventRepository;
import com.ota.flights.infrastructure.persistence.JdbcProviderOfferRepository;
import com.ota.flights.infrastructure.persistence.JdbcProviderSnapshotRepository;
import com.ota.flights.infrastructure.persistence.JdbcRatesVersionStore;
import com.ota.flights.infrastructure.persistence.SpringUnitOfWork;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** PostgreSQL adapters of the application's persistence ports. */
@Configuration(proxyBeanMethods = false)
public class PersistenceConfiguration {

    @Bean
    JdbcProviderOfferRepository providerOfferRepository(JdbcClient jdbc, JdbcTemplate template) {
        return new JdbcProviderOfferRepository(jdbc, template);
    }

    @Bean
    JdbcFlightOfferRepository flightOfferRepository(JdbcClient jdbc, JdbcTemplate template, MeterRegistry registry) {
        return new JdbcFlightOfferRepository(jdbc, template, registry);
    }

    @Bean
    JdbcProcessedEventRepository processedEventRepository(JdbcClient jdbc) {
        return new JdbcProcessedEventRepository(jdbc);
    }

    @Bean
    JdbcProviderSnapshotRepository providerSnapshotRepository(JdbcClient jdbc) {
        return new JdbcProviderSnapshotRepository(jdbc);
    }

    @Bean
    JdbcAggregationJobRepository aggregationJobRepository(JdbcClient jdbc) {
        return new JdbcAggregationJobRepository(jdbc);
    }

    @Bean
    JdbcRatesVersionStore ratesVersionStore(JdbcClient jdbc) {
        return new JdbcRatesVersionStore(jdbc);
    }

    @Bean
    SpringUnitOfWork unitOfWork(PlatformTransactionManager transactionManager, JdbcTemplate jdbc,
                                PersistenceProperties properties) {
        return new SpringUnitOfWork(transactionManager, jdbc, properties.lockTimeout());
    }
}
