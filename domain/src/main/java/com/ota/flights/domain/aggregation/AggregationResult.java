package com.ota.flights.domain.aggregation;

import com.ota.flights.domain.model.FlightOffer;

import java.util.List;
import java.util.Objects;

/**
 * Output of {@link FlightAggregationService}: priced offers in a deterministic order (by group key
 * canonical form, independent of input order), rejections and counters.
 *
 * @param ratesVersion version of the rates snapshot that priced the offers (ADR-0005 rev 3, issue 3)
 */
public record AggregationResult(List<FlightOffer> offers, List<RejectedOffer> rejected, AggregationStats stats,
                                long ratesVersion) {

    public AggregationResult {
        offers = List.copyOf(Objects.requireNonNull(offers, "offers"));
        rejected = List.copyOf(Objects.requireNonNull(rejected, "rejected"));
        Objects.requireNonNull(stats, "stats");
        if (ratesVersion < 0) {
            throw new IllegalArgumentException("ratesVersion must not be negative");
        }
    }
}
