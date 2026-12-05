package com.ota.flights.infrastructure.web;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.AggregateFlightsUseCase;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.infrastructure.events.AggregationJobUpdatedEvent;
import com.ota.flights.infrastructure.json.JsonCodec;
import com.ota.flights.infrastructure.messaging.OfferChangedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@DisplayName("SSE streams")
class SseStreamsTest {

    static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
    static final AggregationRequest MAD_BCN = new AggregationRequest(airport("MAD"), airport("BCN"), DAY);

    /** Records what the drain thread writes. */
    static final class RecordingEmitter extends SseEmitter {
        final List<String> events = new CopyOnWriteArrayList<>();
        final java.util.concurrent.atomic.AtomicInteger heartbeats = new java.util.concurrent.atomic.AtomicInteger();
        volatile boolean completed;

        @Override
        public void send(SseEventBuilder builder) {
            String text = builder.build().stream().map(d -> String.valueOf(d.getData())).collect(Collectors.joining());
            if (text.startsWith(":")) {
                heartbeats.incrementAndGet();
            } else {
                events.add(text);
            }
        }

        @Override
        public void complete() {
            completed = true;
        }
    }

    /** Never returns from a write until released: a stalled client. */
    static final class BlockedEmitter extends SseEmitter {
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new IOException("client gone");
        }
    }

    /** Like Spring's emitter: a write and completion share one lock, so a stuck write also blocks completion. */
    static final class LockedEmitter extends SseEmitter {
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch completedWithError = new CountDownLatch(1);
        final CountDownLatch writing = new CountDownLatch(1);
        private final Object lock = new Object();

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            synchronized (lock) {
                writing.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("client gone");
            }
        }

        @Override
        public void completeWithError(Throwable ex) {
            synchronized (lock) {
                completedWithError.countDown();
            }
        }
    }

    static WebProperties props(int maxStreams, int buffer) {
        return new WebProperties(null, null, null, null, maxStreams, buffer, null, null);
    }

    @Nested
    @DisplayName("hub")
    class Hub {

        @Test
        @DisplayName("a stalled client never blocks the publisher: its stream is dropped when its buffer fills")
        void stalledClient() {
            BlockedEmitter blocked = new BlockedEmitter();
            RecordingEmitter healthy = new RecordingEmitter();
            var queue = new java.util.ArrayDeque<SseEmitter>(List.of(blocked, healthy));
            SseHub hub = new SseHub(props(10, 3), queue::poll);
            hub.open("t");
            hub.open("t");

            for (int i = 0; i < 10; i++) {
                long start = System.nanoTime();
                hub.publish("t"::equals, "e", String.valueOf(i), Map.of("i", i));
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(200));
                int expected = i + 1;
                await().atMost(Duration.ofSeconds(5)).until(() -> healthy.events.size() == expected);
            }

            await().atMost(Duration.ofSeconds(5)).until(() -> hub.openStreams() == 1);
            blocked.release.countDown();
        }

        @Test
        @DisplayName("closing an overflowing stream does not wait for the lock held by its stuck write")
        void overflowDoesNotContendTheEmitterLock() throws InterruptedException {
            LockedEmitter stuck = new LockedEmitter();
            SseHub hub = new SseHub(props(10, 2), () -> stuck);
            hub.open("t");
            assertThat(stuck.writing.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue(); // the open heartbeat is stuck

            long start = System.nanoTime();
            for (int i = 0; i < 5; i++) {                                 // overflows the buffer of 2
                hub.publish("t"::equals, "e", String.valueOf(i), Map.of("i", i));
            }
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(200));
            assertThat(hub.openStreams()).as("the slot is freed at once").isZero();

            stuck.release.countDown();
            assertThat(stuck.completedWithError.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }

        @Test
        @DisplayName("beyond max-streams a new stream is refused with 503 unavailable")
        void cap() {
            SseHub hub = new SseHub(props(2, 10), RecordingEmitter::new);
            hub.open("a");
            hub.open("b");
            assertThatThrownBy(() -> hub.open("c")).isInstanceOf(ApiExceptionHandler.UnavailableException.class);
            assertThat(hub.openStreams()).isEqualTo(2);
        }

        @Test
        @DisplayName("only streams whose topic matches receive an event; heartbeats reach all")
        void topics() {
            RecordingEmitter a = new RecordingEmitter();
            RecordingEmitter b = new RecordingEmitter();
            var queue = new java.util.ArrayDeque<SseEmitter>(List.of(a, b));
            SseHub hub = new SseHub(props(10, 10), queue::poll);
            hub.open("a");
            hub.open("b");

            hub.publish("a"::equals, "e", "1", Map.of("x", 1));
            hub.heartbeat();

            await().atMost(Duration.ofSeconds(5)).until(() -> a.events.size() == 1 && b.events.isEmpty()
                    && a.heartbeats.get() == 2 && b.heartbeats.get() == 2); // one on open, one explicit
        }
    }

    @Nested
    @DisplayName("job streams")
    class Jobs {

        private final Map<UUID, AggregationJob> store = new ConcurrentHashMap<>();
        private final AggregateFlightsUseCase useCase = new AggregateFlightsUseCase() {
            @Override
            public AggregationJob start(AggregationRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Optional<AggregationJob> status(UUID jobId) {
                return Optional.ofNullable(store.get(jobId));
            }
        };

        private JobEventStreams streams(Supplier<SseEmitter> emitters) {
            return new JobEventStreams(new SseHub(props(10, 10), emitters), useCase);
        }

        @Test
        @DisplayName("sends the current state first, ignores older transitions, completes after the final state")
        void forwardOnly() {
            RecordingEmitter emitter = new RecordingEmitter();
            AggregationJob pending = AggregationJob.pending(UUID.randomUUID(), MAD_BCN, NOW);
            AggregationJob running = pending.running();
            store.put(pending.id(), running);
            JobEventStreams streams = streams(() -> emitter);

            streams.subscribe(pending.id());
            streams.on(new AggregationJobUpdatedEvent(pending));          // older than the snapshot: dropped
            AggregationJob done = running.finish(List.of(ProviderOutcome.succeeded(ALPHA, 3, 0, Duration.ZERO)), NOW);
            streams.on(new AggregationJobUpdatedEvent(done));

            await().atMost(Duration.ofSeconds(5)).until(() -> emitter.completed);
            assertThat(emitter.events).hasSize(2);
            assertThat(emitter.events.get(0)).contains("RUNNING");
            assertThat(emitter.events.get(1)).contains("COMPLETED");
        }

        @Test
        @DisplayName("a job run by another instance (no local events) reaches its final state by polling")
        void polling() {
            RecordingEmitter emitter = new RecordingEmitter();
            AggregationJob running = AggregationJob.pending(UUID.randomUUID(), MAD_BCN, NOW).running();
            store.put(running.id(), running);
            JobEventStreams streams = streams(() -> emitter);
            streams.subscribe(running.id());

            store.put(running.id(), running.finish(List.of(ProviderOutcome.timedOut(ALPHA, Duration.ofSeconds(12))), NOW));
            streams.pollOpenJobs();
            streams.pollOpenJobs();                                         // nothing new: nothing sent

            await().atMost(Duration.ofSeconds(5)).until(() -> emitter.completed);
            assertThat(emitter.events).hasSize(2);
            assertThat(emitter.events.get(1)).contains("FAILED");
        }

        @Test
        @DisplayName("a failing snapshot read fails the request and frees the stream slot")
        void snapshotFailure() {
            UUID jobId = UUID.randomUUID();
            java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
            AggregateFlightsUseCase flaky = new AggregateFlightsUseCase() {
                @Override
                public AggregationJob start(AggregationRequest request) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Optional<AggregationJob> status(UUID id) {
                    if (reads.incrementAndGet() > 1) {
                        throw new IllegalStateException("database down");
                    }
                    return Optional.of(AggregationJob.pending(jobId, MAD_BCN, NOW));
                }
            };
            RecordingEmitter emitter = new RecordingEmitter();
            SseHub hub = new SseHub(props(10, 10), () -> emitter);

            assertThatThrownBy(() -> new JobEventStreams(hub, flaky).subscribe(jobId))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(hub.openStreams()).isZero();
            await().atMost(Duration.ofSeconds(5)).until(() -> emitter.completed);
        }

        @Test
        @DisplayName("an unknown job is refused before a stream opens")
        void unknown() {
            assertThatThrownBy(() -> streams(RecordingEmitter::new).subscribe(UUID.randomUUID()))
                    .isInstanceOf(ApiExceptionHandler.NotFoundException.class);
        }
    }

    @Nested
    @DisplayName("offer-change streams")
    class Offers {

        @Test
        @DisplayName("a change reaches streams whose route filter matches, with the change id as event id")
        void filter() {
            RecordingEmitter madBcn = new RecordingEmitter();
            RecordingEmitter madJfk = new RecordingEmitter();
            RecordingEmitter all = new RecordingEmitter();
            var queue = new java.util.ArrayDeque<SseEmitter>(List.of(madBcn, madJfk, all));
            OfferChangeBroadcaster broadcaster = new OfferChangeBroadcaster(new SseHub(props(10, 10), queue::poll));
            broadcaster.subscribe(OfferChangeBroadcaster.Filter.parse("MAD", "BCN", DAY));
            broadcaster.subscribe(OfferChangeBroadcaster.Filter.parse("MAD", "JFK", null));
            broadcaster.subscribe(OfferChangeBroadcaster.Filter.parse(null, null, null));

            UUID changeId = UUID.randomUUID();
            OfferChange change = new OfferChange(OfferChange.Type.UPDATED, new FlightOfferId(UUID.randomUUID()),
                    new RouteKey(airport("MAD"), airport("BCN"), DAY), NOW, eur("100.10"), eur("95.00"));
            broadcaster.on(new OfferChangedEvent(new JsonCodec.PublishedChange(changeId, UUID.randomUUID(), change)));

            await().atMost(Duration.ofSeconds(5)).until(() -> madBcn.events.size() == 1 && all.events.size() == 1);
            assertThat(madBcn.events.get(0)).contains(changeId.toString()).contains("amount=95.00").contains("UPDATED");
            assertThat(madJfk.events).isEmpty();
        }

        @Test
        @DisplayName("an invalid filter code is a 400 field error")
        void badFilter() {
            assertThatThrownBy(() -> OfferChangeBroadcaster.Filter.parse("MADRID", null, null))
                    .isInstanceOf(com.ota.flights.application.port.in.InvalidRequestException.class);
        }
    }
}
