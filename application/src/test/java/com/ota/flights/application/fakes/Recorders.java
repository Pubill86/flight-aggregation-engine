package com.ota.flights.application.fakes;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.AggregationJobNotifier;
import com.ota.flights.application.port.out.AggregationJobRepository;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.OfferChangeNotifier;
import com.ota.flights.application.port.out.RawOfferPublisher;
import com.ota.flights.application.port.out.UnitOfWork;
import com.ota.flights.domain.model.ProviderId;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class Recorders {

    private Recorders() {
    }

    public static final class Publisher implements RawOfferPublisher {
        public final List<OfferBatch> batches = new ArrayList<>();
        public ProviderId failFor;
        /** Optional downstream, e.g. the ingestion use case for an in-process pipeline. */
        public Consumer<OfferBatch> downstream = b -> { };

        @Override
        public void publish(OfferBatch batch) {
            if (batch.provider().equals(failFor)) {
                throw new IllegalStateException("broker unavailable");
            }
            batches.add(batch);
            downstream.accept(batch);
        }
    }

    public static class Jobs implements AggregationJobRepository, AggregationJobNotifier {
        public final Map<UUID, AggregationJob> saved = new HashMap<>();
        public final List<AggregationJob> history = new ArrayList<>();
        public final List<AggregationJob> notified = new ArrayList<>();
        public boolean notifierFails;

        @Override
        public void save(AggregationJob job) {
            saved.put(job.id(), job);
            history.add(job);
        }

        @Override
        public boolean saveIfUnfinished(AggregationJob job) {
            AggregationJob stored = saved.get(job.id());
            if (stored != null && stored.status().isFinal()) {
                return false;
            }
            save(job);
            return true;
        }

        @Override
        public List<AggregationJob> findUnfinishedCreatedBefore(java.time.Instant before, int limit) {
            return saved.values().stream().filter(j -> !j.status().isFinal() && j.createdAt().isBefore(before))
                    .limit(limit).toList();
        }

        @Override
        public int deleteFinishedBefore(java.time.Instant before, int limit) {
            var doomed = saved.values().stream()
                    .filter(j -> j.status().isFinal() && j.completedAt().isBefore(before)).map(AggregationJob::id)
                    .limit(limit).toList();
            doomed.forEach(saved::remove);
            return doomed.size();
        }

        @Override
        public Optional<AggregationJob> findById(UUID id) {
            return Optional.ofNullable(saved.get(id));
        }

        @Override
        public void jobUpdated(AggregationJob job) {
            if (notifierFails) {
                throw new IllegalStateException("SSE broken");
            }
            notified.add(job);
        }
    }

    public static final class Changes implements OfferChangeNotifier {
        public final List<OfferChange> all = new ArrayList<>();

        @Override
        public void offersChanged(UUID causationEventId, List<OfferChange> changes) {
            all.addAll(changes);
        }
    }

    /** Executes immediately; counts transactions. A real adapter would roll back on exception. */
    public static final class DirectUnitOfWork implements UnitOfWork {
        public int transactions;
        public int rolledBack;

        @Override
        public <T> T inTransaction(Supplier<T> work) {
            transactions++;
            try {
                return work.get();
            } catch (RuntimeException e) {
                rolledBack++;
                throw e;
            }
        }
    }
}
