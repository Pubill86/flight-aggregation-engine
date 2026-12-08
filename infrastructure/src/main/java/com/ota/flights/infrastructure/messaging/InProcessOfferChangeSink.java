package com.ota.flights.infrastructure.messaging;

import com.ota.flights.infrastructure.json.JsonCodec;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Objects;

/**
 * In-process pipeline mode ({@code flights.pipeline.mode=in-process}): relayed changes become Spring
 * application events ({@link OfferChangedEvent}) for in-process subscribers such as {@code OfferChangeBroadcaster} (ADR-0008).
 */
public class InProcessOfferChangeSink implements OfferChangeSink {

    private final ApplicationEventPublisher events;

    public InProcessOfferChangeSink(ApplicationEventPublisher events) {
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public void deliver(List<OutboxRecord> records) {
        records.forEach(r -> events.publishEvent(new OfferChangedEvent(JsonCodec.offerChange(r.payload()))));
    }
}
