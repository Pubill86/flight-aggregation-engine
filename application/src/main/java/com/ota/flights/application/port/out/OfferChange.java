package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.model.Money;

import java.util.Objects;

/**
 * A change to the search read model, published through the outbox (cache invalidation, SSE).
 *
 * @param previousPrice {@code null} when created
 * @param newPrice      {@code null} when removed
 */
public record OfferChange(Type type, FlightOfferId id, RouteKey route, Money previousPrice, Money newPrice) {

    public enum Type { CREATED, UPDATED, REMOVED }

    public OfferChange {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(route, "route");
        if ((type == Type.CREATED) != (previousPrice == null) || (type == Type.REMOVED) != (newPrice == null)) {
            throw new IllegalArgumentException("prices inconsistent with change type " + type);
        }
    }
}
