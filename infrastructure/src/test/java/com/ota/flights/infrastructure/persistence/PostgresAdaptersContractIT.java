package com.ota.flights.infrastructure.persistence;

import com.ota.flights.application.contract.AggregationJobRepositoryContract;
import com.ota.flights.application.contract.FlightOfferRepositoryContract;
import com.ota.flights.application.contract.ProcessedEventRepositoryContract;
import com.ota.flights.application.contract.ProviderOfferRepositoryContract;
import com.ota.flights.application.contract.ProviderSnapshotRepositoryContract;
import com.ota.flights.application.contract.RatesVersionStoreContract;
import com.ota.flights.application.contract.UnitOfWorkContract;
import com.ota.flights.application.port.out.AggregationJobRepository;
import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.application.port.out.ProcessedEventRepository;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.application.port.out.ProviderSnapshotRepository;
import com.ota.flights.application.port.out.RatesVersionStore;
import com.ota.flights.application.port.out.UnitOfWork;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.function.Supplier;

/** The PostgreSQL adapters held to the same contracts as the in-memory fakes (Testcontainers; needs Docker). */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("PostgreSQL adapters")
class PostgresAdaptersContractIT {

    private final UnitOfWork unitOfWork = PostgresSupport.unitOfWork(Duration.ofSeconds(5));

    @BeforeEach
    void cleanDatabase() {
        PostgresSupport.reset();
    }

    @Nested
    @DisplayName("ProviderOfferRepository")
    class ProviderOffers extends ProviderOfferRepositoryContract {
        private final JdbcProviderOfferRepository repository =
                new JdbcProviderOfferRepository(PostgresSupport.client(), PostgresSupport.template());

        @Override
        protected ProviderOfferRepository repository() {
            return repository;
        }

        @Override
        protected <T> T inTransaction(Supplier<T> work) {
            return unitOfWork.inTransaction(work);
        }
    }

    @Nested
    @DisplayName("FlightOfferRepository")
    class FlightOffers extends FlightOfferRepositoryContract {
        private final JdbcFlightOfferRepository repository =
                new JdbcFlightOfferRepository(PostgresSupport.client(), PostgresSupport.template());

        @Override
        protected FlightOfferRepository repository() {
            return repository;
        }
    }

    @Nested
    @DisplayName("ProcessedEventRepository")
    class ProcessedEvents extends ProcessedEventRepositoryContract {
        private final JdbcProcessedEventRepository repository = new JdbcProcessedEventRepository(PostgresSupport.client());

        @Override
        protected ProcessedEventRepository repository() {
            return repository;
        }
    }

    @Nested
    @DisplayName("ProviderSnapshotRepository")
    class Snapshots extends ProviderSnapshotRepositoryContract {
        private final JdbcProviderSnapshotRepository repository = new JdbcProviderSnapshotRepository(PostgresSupport.client());

        @Override
        protected ProviderSnapshotRepository repository() {
            return repository;
        }

        @Override
        protected <T> T inTransaction(Supplier<T> work) {
            return unitOfWork.inTransaction(work);
        }
    }

    @Nested
    @DisplayName("AggregationJobRepository")
    class Jobs extends AggregationJobRepositoryContract {
        private final JdbcAggregationJobRepository repository = new JdbcAggregationJobRepository(PostgresSupport.client());

        @Override
        protected AggregationJobRepository repository() {
            return repository;
        }
    }

    @Nested
    @DisplayName("UnitOfWork")
    class Transactions extends UnitOfWorkContract {
        private final JdbcProcessedEventRepository store = new JdbcProcessedEventRepository(PostgresSupport.client());

        @Override
        protected UnitOfWork unitOfWork() {
            return unitOfWork;
        }

        @Override
        protected void write(String marker) {
            store.record(id(marker), java.time.Instant.now());
        }

        @Override
        protected boolean written(String marker) {
            return store.exists(id(marker));
        }

        private static java.util.UUID id(String marker) {
            return java.util.UUID.nameUUIDFromBytes(marker.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    @Nested
    @DisplayName("RatesVersionStore")
    class RatesVersions extends RatesVersionStoreContract {
        private final JdbcRatesVersionStore store = new JdbcRatesVersionStore(PostgresSupport.client());

        @Override
        protected RatesVersionStore store() {
            return store;
        }
    }
}
