package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;

import java.util.Objects;

/** Durable identity of a provider quote: UNIQUE(provider_id, provider_offer_id) (ADR-0002 §4). */
public record ProviderOfferKey(ProviderId provider, String providerOfferId) {

    public ProviderOfferKey {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(providerOfferId, "providerOfferId");
    }

    public static ProviderOfferKey of(ProviderOffer offer) {
        return new ProviderOfferKey(offer.provider(), offer.providerOfferId());
    }
}
