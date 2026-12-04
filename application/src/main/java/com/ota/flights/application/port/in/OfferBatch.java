package com.ota.flights.application.port.in;

import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One provider's <strong>complete</strong> answer for one route: the unit of ingestion, of idempotency and of
 * snapshot supersede (ADR-0005 rev 3). Offers of this provider on this route that are absent from a newer batch
 * are withdrawn, so a batch must never be a partial page of an answer. Empty batches are valid ("no flights").
 *
 * @param eventId       stable id; redeliveries of the same batch carry the same id
 * @param jobId         aggregation job that produced it, or {@code null} for scheduled ingestion
 * @param route         the route that was queried; every offer must be on it
 * @param correlationId propagated to logs and the DLQ
 * @param fetchedAt     when the provider answered; orders snapshots and quotes (instances must be NTP-synced)
 */
public record OfferBatch(UUID eventId, UUID jobId, ProviderId provider, RouteKey route, String correlationId,
                         List<ProviderOffer> offers, Instant fetchedAt) {

    public OfferBatch {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(fetchedAt, "fetchedAt");
        offers = List.copyOf(Objects.requireNonNull(offers, "offers"));
        for (ProviderOffer offer : offers) {
            if (!offer.provider().equals(provider)) {
                throw new IllegalArgumentException("batch of " + provider + " contains an offer of " + offer.provider());
            }
            if (!RouteKey.of(offer).equals(route)) {
                throw new IllegalArgumentException("batch for " + route.asKey() + " contains an offer on "
                        + RouteKey.of(offer).asKey() + ": adapters must drop off-route offers as malformed");
            }
        }
    }
}
