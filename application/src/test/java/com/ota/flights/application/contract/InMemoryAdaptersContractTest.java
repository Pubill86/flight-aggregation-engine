package com.ota.flights.application.contract;

import com.ota.flights.application.fakes.InMemoryFlightOfferRepository;
import com.ota.flights.application.fakes.InMemoryIdempotency;
import com.ota.flights.application.fakes.InMemoryProviderOfferRepository;
import com.ota.flights.application.fakes.InMemoryProviderSnapshots;
import com.ota.flights.application.fakes.InMemoryRatesVersions;
import com.ota.flights.application.fakes.InMemorySearchCache;
import com.ota.flights.application.fakes.Recorders;
import com.ota.flights.application.port.out.AggregationJobRepository;
import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.application.port.out.IdempotencyGuard;
import com.ota.flights.application.port.out.ProcessedEventRepository;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.application.port.out.ProviderSnapshotRepository;
import com.ota.flights.application.port.out.RatesVersionStore;
import com.ota.flights.application.port.out.SearchCachePort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;

/**
 * The in-memory fakes used by every use-case test obey the same contracts as the real adapters (phase-3 entry
 * criterion #1), so use-case tests stay meaningful once the adapters replace them.
 */
@DisplayName("In-memory fakes honour the port contracts")
class InMemoryAdaptersContractTest {

    @Nested
    @DisplayName("ProviderOfferRepository")
    class ProviderOffers extends ProviderOfferRepositoryContract {
        private final InMemoryProviderOfferRepository repository = new InMemoryProviderOfferRepository();

        @Override
        protected ProviderOfferRepository repository() {
            return repository;
        }
    }

    @Nested
    @DisplayName("FlightOfferRepository")
    class FlightOffers extends FlightOfferRepositoryContract {
        private final InMemoryFlightOfferRepository repository = new InMemoryFlightOfferRepository();

        @Override
        protected FlightOfferRepository repository() {
            return repository;
        }
    }

    @Nested
    @DisplayName("ProcessedEventRepository")
    class ProcessedEvents extends ProcessedEventRepositoryContract {
        private final InMemoryIdempotency.Processed repository = new InMemoryIdempotency().processed;

        @Override
        protected ProcessedEventRepository repository() {
            return repository;
        }
    }

    @Nested
    @DisplayName("ProviderSnapshotRepository")
    class Snapshots extends ProviderSnapshotRepositoryContract {
        private final InMemoryProviderSnapshots repository = new InMemoryProviderSnapshots();

        @Override
        protected ProviderSnapshotRepository repository() {
            return repository;
        }
    }

    @Nested
    @DisplayName("AggregationJobRepository")
    class Jobs extends AggregationJobRepositoryContract {
        private final Recorders.Jobs repository = new Recorders.Jobs();

        @Override
        protected AggregationJobRepository repository() {
            return repository;
        }
    }

    @Nested
    @DisplayName("RatesVersionStore")
    class RatesVersions extends RatesVersionStoreContract {
        private final InMemoryRatesVersions store = new InMemoryRatesVersions();

        @Override
        protected RatesVersionStore store() {
            return store;
        }
    }

    @Nested
    @DisplayName("IdempotencyGuard")
    class Guard extends IdempotencyGuardContract {
        private final InMemoryIdempotency.Guard guard = new InMemoryIdempotency().guard;

        @Override
        protected IdempotencyGuard guard() {
            return guard;
        }
    }

    @Nested
    @DisplayName("UnitOfWork")
    class Transactions extends UnitOfWorkContract {
        private final Recorders.DirectUnitOfWork unitOfWork = new Recorders.DirectUnitOfWork();
        private final java.util.Set<String> store = new java.util.HashSet<>();

        @Override
        protected com.ota.flights.application.port.out.UnitOfWork unitOfWork() {
            return unitOfWork;
        }

        @Override
        protected void write(String marker) {
            store.add(marker);
        }

        @Override
        protected boolean written(String marker) {
            return store.contains(marker);
        }

        @Override
        protected boolean rollsBack() {
            return false;
        }
    }

    @Nested
    @DisplayName("SearchCachePort")
    class Cache extends SearchCachePortContract {
        private final InMemorySearchCache cache = new InMemorySearchCache();

        @Override
        protected SearchCachePort cache() {
            return cache;
        }
    }
}
