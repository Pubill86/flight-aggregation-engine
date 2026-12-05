package com.ota.flights.infrastructure.messaging;

import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.infrastructure.json.JsonCodec;
import com.ota.flights.infrastructure.persistence.PostgresSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.priced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Transactional outbox and its single active relay on PostgreSQL (ADR-0005 rev 3; needs Docker). */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("Outbox relay")
class OutboxRelayIT {

    private final JdbcTemplate jdbc = PostgresSupport.template();
    private final TransactionTemplate transactions =
            new TransactionTemplate(new DataSourceTransactionManager(PostgresSupport.dataSource()));
    private final OutboxOfferChangeNotifier notifier = new OutboxOfferChangeNotifier(jdbc, UUID::randomUUID);
    private final List<OutboxRecord> delivered = new ArrayList<>();
    private final FlightOffer offer = priced(offer(ALPHA, "A1", madBcn(), eur("80")));

    @BeforeEach
    void clean() {
        PostgresSupport.reset();
    }

    private OfferChange created() {
        return new OfferChange(OfferChange.Type.CREATED, offer.id(), RouteKey.of(offer), CLOCK.instant(), null,
                offer.finalPrice());
    }

    @Test
    @DisplayName("relays committed changes in id order, keyed by offer id, exactly once")
    void relaysInOrder() {
        UUID causation = UUID.randomUUID();
        transactions.executeWithoutResult(s -> notifier.offersChanged(causation, List.of(created())));
        transactions.executeWithoutResult(s -> notifier.offersChanged(causation, List.of(new OfferChange(
                OfferChange.Type.REMOVED, offer.id(), RouteKey.of(offer), CLOCK.instant(), offer.finalPrice(), null))));
        var relay = new OutboxRelay(jdbc, transactions, delivered::addAll, 500);

        assertThat(relay.relayOnce()).isEqualTo(2);
        assertThat(relay.relayOnce()).isZero();

        assertThat(delivered).extracting(OutboxRecord::key).containsOnly(offer.id().toString());
        assertThat(delivered).extracting(r -> JsonCodec.offerChange(r.payload()).change().type())
                .containsExactly(OfferChange.Type.CREATED, OfferChange.Type.REMOVED);
        assertThat(delivered).extracting(r -> JsonCodec.offerChange(r.payload()).causationId()).containsOnly(causation);
        assertThat(delivered.get(0).id()).isLessThan(delivered.get(1).id());
    }

    @Test
    @DisplayName("a change whose transaction rolled back is never relayed")
    void rolledBack() {
        assertThatThrownBy(() -> transactions.executeWithoutResult(s -> {
            notifier.offersChanged(UUID.randomUUID(), List.of(created()));
            throw new IllegalStateException("rollback");
        })).hasMessage("rollback");

        assertThat(new OutboxRelay(jdbc, transactions, delivered::addAll, 500).relayOnce()).isZero();
    }

    @Test
    @DisplayName("a failing sink leaves the rows unsent; they are relayed by the next run")
    void failingSink() {
        transactions.executeWithoutResult(s -> notifier.offersChanged(UUID.randomUUID(), List.of(created())));
        OutboxRelay broken = new OutboxRelay(jdbc, transactions, records -> {
            throw new IllegalStateException("broker down");
        }, 500);

        broken.relay(); // logs, never throws
        assertThat(new OutboxRelay(jdbc, transactions, delivered::addAll, 500).relayOnce()).isEqualTo(1);
    }

    @Test
    @DisplayName("only one relay is active: a second instance skips while the first holds the lock")
    void singleActive() throws Exception {
        transactions.executeWithoutResult(s -> notifier.offersChanged(UUID.randomUUID(), List.of(created())));
        CountDownLatch inSink = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        OutboxRelay first = new OutboxRelay(jdbc, transactions, records -> {
            inSink.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            delivered.addAll(records);
        }, 500);
        var running = CompletableFuture.supplyAsync(first::relayOnce);
        assertThat(inSink.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(new OutboxRelay(jdbc, transactions, delivered::addAll, 500).relayOnce()).isEqualTo(-1);

        release.countDown();
        assertThat(running.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        assertThat(delivered).hasSize(1);
    }

    @Test
    @DisplayName("relay drains more than one batch per run; purge removes only old sent rows")
    void batchesAndPurge() {
        transactions.executeWithoutResult(s -> notifier.offersChanged(UUID.randomUUID(),
                IntStream.range(0, 7).mapToObj(i -> created()).toList()));
        new OutboxRelay(jdbc, transactions, delivered::addAll, 3).relay();
        assertThat(delivered).hasSize(7);

        transactions.executeWithoutResult(s -> notifier.offersChanged(UUID.randomUUID(), List.of(created())));
        jdbc.update("UPDATE outbox_event SET sent_at = now() - interval '2 days' WHERE id IN "
                + "(SELECT id FROM outbox_event WHERE sent_at IS NOT NULL ORDER BY id LIMIT 4)");
        var relay = new OutboxRelay(jdbc, transactions, delivered::addAll, 3);

        assertThat(relay.purgeSent(Duration.ofDays(1), 3, 10)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_event", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE sent_at IS NULL", Integer.class)).isEqualTo(1);
    }
}
