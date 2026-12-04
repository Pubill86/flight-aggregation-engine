package com.ota.flights.application.fakes;

import com.ota.flights.application.port.out.IdempotencyGuard;
import com.ota.flights.application.port.out.ProcessedEventRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Redis guard and PostgreSQL processed-event table, in memory. */
public final class InMemoryIdempotency {

    public final Guard guard = new Guard();
    public final Processed processed = new Processed();

    public static final class Guard implements IdempotencyGuard {
        public final Map<String, Reservation> keys = new HashMap<>();
        public final List<String> released = new ArrayList<>();
        public final List<String> completed = new ArrayList<>();
        /** Simulates Redis being unreachable: every call throws. */
        public boolean down;

        @Override
        public Reservation tryAcquire(String key, Duration ttl) {
            failIfDown();
            Reservation current = keys.get(key);
            if (current == null) {
                keys.put(key, Reservation.IN_PROGRESS);
                return Reservation.ACQUIRED;
            }
            return current;
        }

        @Override
        public void complete(String key, Duration ttl) {
            failIfDown();
            completed.add(key);
            keys.put(key, Reservation.ALREADY_COMPLETED);
        }

        @Override
        public void release(String key) {
            failIfDown();
            keys.remove(key);
            released.add(key);
        }

        /** Simulates Redis losing its data (restart without persistence, eviction). */
        public void flush() {
            keys.clear();
        }

        private void failIfDown() {
            if (down) {
                throw new IllegalStateException("redis unreachable");
            }
        }
    }

    public static final class Processed implements ProcessedEventRepository {
        public final Set<UUID> ids = new HashSet<>();
        public final Map<UUID, Instant> recordedAt = new HashMap<>();
        /** Simulates the exists/record race: exists() answers false although the event may be recorded. */
        public boolean blindExists;

        @Override
        public boolean exists(UUID eventId) {
            return !blindExists && ids.contains(eventId);
        }

        @Override
        public void record(UUID eventId, Instant processedAt) {
            if (!ids.add(eventId)) {
                throw new IllegalStateException("duplicate key: processed_event " + eventId);
            }
            recordedAt.put(eventId, processedAt);
        }

        @Override
        public int deleteRecordedBefore(Instant before, int limit) {
            var doomed = recordedAt.entrySet().stream().filter(e -> e.getValue().isBefore(before))
                    .map(Map.Entry::getKey).limit(limit).toList();
            doomed.forEach(id -> {
                ids.remove(id);
                recordedAt.remove(id);
            });
            return doomed.size();
        }
    }
}
