package com.ota.flights.domain.model;

import java.util.Objects;

/**
 * An offer exactly as a provider quoted it, already normalized to the canonical model.
 * The base price never contains OTA markup (markup is applied once, by {@code PricingService}).
 */
public record ProviderOffer(
        ProviderId provider,
        String providerOfferId,
        Itinerary itinerary,
        FareAttributes fare,
        Money basePrice) {

    public ProviderOffer {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(providerOfferId, "providerOfferId");
        Objects.requireNonNull(itinerary, "itinerary");
        Objects.requireNonNull(fare, "fare");
        Objects.requireNonNull(basePrice, "basePrice");
        providerOfferId = providerOfferId.strip();
        if (providerOfferId.isEmpty() || providerOfferId.length() > 128) {
            throw new IllegalArgumentException("providerOfferId must have 1..128 characters");
        }
    }

    public ItineraryFingerprint fingerprint() {
        return itinerary.fingerprint();
    }

    public OfferGroupKey groupKey() {
        return new OfferGroupKey(fingerprint(), fare);
    }
}
