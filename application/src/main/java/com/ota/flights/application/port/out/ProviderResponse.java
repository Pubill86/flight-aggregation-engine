package com.ota.flights.application.port.out;

import com.ota.flights.domain.model.ProviderOffer;

import java.util.List;
import java.util.Objects;

/**
 * Parsed provider answer.
 *
 * @param malformedRecords records the adapter could not map to the canonical model and skipped
 */
public record ProviderResponse(List<ProviderOffer> offers, int malformedRecords) {

    public ProviderResponse {
        offers = List.copyOf(Objects.requireNonNull(offers, "offers"));
        if (malformedRecords < 0) {
            throw new IllegalArgumentException("malformedRecords must not be negative");
        }
    }
}
