package com.ota.flights.domain.aggregation;

import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.validation.ValidationResult;

import java.util.Objects;

/** An offer filtered out by validation, with every reason (for metrics, logs and the DLQ). */
public record RejectedOffer(ProviderOffer offer, ValidationResult result) {

    public RejectedOffer {
        Objects.requireNonNull(offer, "offer");
        Objects.requireNonNull(result, "result");
        if (result.isValid()) {
            throw new IllegalArgumentException("a rejected offer needs at least one violation");
        }
    }
}
