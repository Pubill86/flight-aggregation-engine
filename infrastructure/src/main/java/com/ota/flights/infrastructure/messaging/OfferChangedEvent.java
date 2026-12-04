package com.ota.flights.infrastructure.messaging;

import com.ota.flights.infrastructure.json.JsonCodec;

import java.util.Objects;

/** A relayed read-model change, as an in-process application event. */
public record OfferChangedEvent(JsonCodec.PublishedChange change) {

    public OfferChangedEvent {
        Objects.requireNonNull(change, "change");
    }
}
