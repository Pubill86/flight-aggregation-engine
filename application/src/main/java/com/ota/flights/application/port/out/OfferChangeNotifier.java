package com.ota.flights.application.port.out;

import java.util.List;
import java.util.UUID;

/**
 * Records read-model changes. Called <b>inside</b> the unit of work so the production implementation can
 * write outbox rows atomically with the data (ADR-0005); the relay publishes them to {@code flight.aggregated}.
 */
public interface OfferChangeNotifier {

    void offersChanged(UUID causationEventId, List<OfferChange> changes);
}
