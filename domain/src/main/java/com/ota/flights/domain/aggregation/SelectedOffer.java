package com.ota.flights.domain.aggregation;

import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderOffer;

import java.util.Objects;

/** The cheapest offer of a deduplication group, before pricing. */
public record SelectedOffer(OfferGroupKey key, ProviderOffer winner, int offerCount) {

    public SelectedOffer {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(winner, "winner");
        if (!key.equals(winner.groupKey())) {
            throw new IllegalArgumentException("winner does not belong to group " + key);
        }
        if (offerCount < 1) {
            throw new IllegalArgumentException("offerCount must be >= 1");
        }
    }
}
