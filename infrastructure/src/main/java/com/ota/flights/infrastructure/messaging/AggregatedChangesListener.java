package com.ota.flights.infrastructure.messaging;

import com.ota.flights.infrastructure.json.JsonCodec;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.kafka.listener.MessageListener;

import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Raises every {@code flight.aggregated} record as an {@link OfferChangedEvent} on this instance, so the
 * offer-change SSE streams work on any instance in Kafka mode (ADR-0008). Its container reads all partitions from the
 * end with no group management and never commits. An unreadable record is logged and skipped: the stream is a best
 * effort notification, and the read model is already correct.
 */
public class AggregatedChangesListener implements MessageListener<String, String> {

    private static final Logger LOG = Logger.getLogger(AggregatedChangesListener.class.getName());

    private final ApplicationEventPublisher events;

    public AggregatedChangesListener(ApplicationEventPublisher events) {
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public void onMessage(ConsumerRecord<String, String> record) {
        try {
            events.publishEvent(new OfferChangedEvent(JsonCodec.offerChange(record.value())));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "skipping unreadable change at " + record.partition() + "@" + record.offset(), e);
        }
    }
}
