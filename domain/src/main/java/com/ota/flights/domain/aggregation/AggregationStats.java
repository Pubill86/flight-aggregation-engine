package com.ota.flights.domain.aggregation;

import com.ota.flights.domain.validation.ViolationCode;

import java.util.Map;
import java.util.Objects;

/**
 * Counters of one aggregation run. Invariant: {@code received == rejected + duplicatesCollapsed + published}.
 * {@code rejectionsByReason} counts each violation code once per offer, so its sum may exceed {@code rejected}.
 */
public record AggregationStats(int received, int rejected, int duplicatesCollapsed, int published,
                               Map<ViolationCode, Long> rejectionsByReason) {

    public AggregationStats {
        Objects.requireNonNull(rejectionsByReason, "rejectionsByReason");
        rejectionsByReason = Map.copyOf(rejectionsByReason);
        if (received < 0 || rejected < 0 || duplicatesCollapsed < 0 || published < 0) {
            throw new IllegalArgumentException("counters must not be negative");
        }
        if (received != rejected + duplicatesCollapsed + published) {
            throw new IllegalArgumentException("received must equal rejected + duplicatesCollapsed + published");
        }
    }
}
