package com.ota.flights.infrastructure.messaging;

import com.ota.flights.application.port.in.IngestResult;
import com.ota.flights.application.port.in.OfferBatch;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.infrastructure.json.JsonCodec;
import com.ota.flights.infrastructure.json.MalformedMessageException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.CLOCK;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.airport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Raw offer listener (ADR-0005 rev 3)")
class RawOfferListenerTest {

    private final OfferBatch batch = new OfferBatch(UUID.randomUUID(), null, ALPHA,
            new RouteKey(airport("MAD"), airport("BCN"), DAY), "c", List.of(), CLOCK.instant());
    private final ConsumerRecord<String, String> record =
            new ConsumerRecord<>("flight.raw", 0, 0, batch.route().asKey(), JsonCodec.offerBatch(batch));
    private final RecordingAck ack = new RecordingAck();

    @Test
    @DisplayName("acknowledges after the use case returned (processed, duplicate or stale)")
    void acknowledges() {
        for (IngestResult result : List.of(IngestResult.duplicate(), IngestResult.stale())) {
            new RawOfferListener(b -> result).onRecord(record, ack);
        }
        assertThat(ack.events).containsExactly("ack", "ack");
    }

    @Test
    @DisplayName("a batch in progress elsewhere is re-seeked after 1 s, never acknowledged nor failed")
    void inProgress() {
        new RawOfferListener(b -> IngestResult.inProgress()).onRecord(record, ack);

        assertThat(ack.events).containsExactly("nack PT1S");
    }

    @Test
    @DisplayName("a failure is not acknowledged: it reaches the container's error handler")
    void failure() {
        var listener = new RawOfferListener(b -> {
            throw new IllegalStateException("db down");
        });

        assertThatThrownBy(() -> listener.onRecord(record, ack)).hasMessage("db down");
        assertThat(ack.events).isEmpty();
    }

    @Test
    @DisplayName("an undecodable record fails as malformed before the use case runs")
    void malformed() {
        var listener = new RawOfferListener(b -> {
            throw new AssertionError("must not be called");
        });

        assertThatThrownBy(() -> listener.onRecord(new ConsumerRecord<>("flight.raw", 0, 1, "k", "{"), ack))
                .isInstanceOf(MalformedMessageException.class);
        assertThat(ack.events).isEmpty();
    }

    private static final class RecordingAck implements Acknowledgment {
        final List<String> events = new ArrayList<>();

        @Override
        public void acknowledge() {
            events.add("ack");
        }

        @Override
        public void nack(Duration sleep) {
            events.add("nack " + sleep);
        }
    }
}
