package com.ota.flights.domain.model;

import java.util.Objects;

/**
 * The aggregated, sellable offer: the cheapest valid provider offer of a group, priced once.
 * Created by {@code PricingService}; the invariants below make an inconsistent price impossible:
 * all amounts share the selling currency and {@code basePrice + markup == finalPrice}.
 */
public record FlightOffer(
        FlightOfferId id,
        ProviderOffer selectedOffer,
        Money basePrice,
        Money markup,
        Money finalPrice,
        int offerCount) {

    public FlightOffer {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(selectedOffer, "selectedOffer");
        Objects.requireNonNull(basePrice, "basePrice");
        Objects.requireNonNull(markup, "markup");
        Objects.requireNonNull(finalPrice, "finalPrice");
        if (!id.equals(selectedOffer.groupKey().offerId())) {
            throw new IllegalArgumentException("id does not belong to the selected offer's group");
        }
        if (!basePrice.plus(markup).equals(finalPrice)) {
            throw new IllegalArgumentException("basePrice + markup must equal finalPrice");
        }
        if (offerCount < 1) {
            throw new IllegalArgumentException("offerCount must be >= 1");
        }
    }

    public Itinerary itinerary() {
        return selectedOffer.itinerary();
    }

    public FareAttributes fare() {
        return selectedOffer.fare();
    }

    public ItineraryFingerprint fingerprint() {
        return selectedOffer.fingerprint();
    }

    public OfferGroupKey groupKey() {
        return selectedOffer.groupKey();
    }
}
