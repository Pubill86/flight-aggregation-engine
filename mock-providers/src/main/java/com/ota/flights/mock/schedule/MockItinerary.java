package com.ota.flights.mock.schedule;

import java.math.BigDecimal;
import java.util.List;

/**
 * A flight combination in the shared "real world" schedule that every provider sells a view of.
 *
 * @param key          stable identity used to derive provider offer ids
 * @param basePriceEur reference fare; each provider quotes its own variation
 * @param dirty        deliberately invalid (dead leg or broken connection)
 */
public record MockItinerary(String key, List<MockLeg> legs, BigDecimal basePriceEur, boolean dirty) {
}
