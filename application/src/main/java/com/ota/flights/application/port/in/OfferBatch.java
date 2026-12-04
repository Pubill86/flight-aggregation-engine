package com.ota.flights.application.port.in;

import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Offers fetched from one provider in one call: the unit of ingestion and of idempotency.
 *
 * @param eventId       stable id; redeliveries of the same batch carry the same id
 * @param jobId         aggregation job that produced it, or {@code null} for scheduled ingestion
 * @param correlationId propagated to logs and the DLQ
 */
public record OfferBatch(UUID eventId, UUID jobId, ProviderId provider, String correlationId,
                         List<ProviderOffer> offers, Instant fetchedAt) {

    public OfferBatch {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(fetchedAt, "fetchedAt");
        offers = List.copyOf(Objects.requireNonNull(offers, "offers"));
        for (ProviderOffer offer : offers) {
            if (!offer.provider().equals(provider)) {
                throw new IllegalArgumentException("batch of " + provider + " contains an offer of " + offer.provider());
            }
        }
    }
}
