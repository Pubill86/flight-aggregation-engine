package com.ota.flights.domain.model;

import java.util.Objects;

/**
 * Commercial attributes that make two offers on the same itinerary different products (ADR-0002).
 * Adapters map missing provider data to {@link #economyBasic()}'s explicit defaults.
 */
public record FareAttributes(CabinClass cabin, int checkedBags, boolean refundable) {

    public FareAttributes {
        Objects.requireNonNull(cabin, "cabin");
        if (checkedBags < 0 || checkedBags > 9) {
            throw new IllegalArgumentException("checkedBags must be within 0..9: " + checkedBags);
        }
    }

    /** ECONOMY, no checked bag, non-refundable. */
    public static FareAttributes economyBasic() {
        return new FareAttributes(CabinClass.ECONOMY, 0, false);
    }

    String canonicalForm() {
        return cabin.name() + "|" + checkedBags + "|" + (refundable ? "R" : "N");
    }
}
