package com.ota.flights.mock.schedule;

import java.math.BigDecimal;

/** One provider's quote for an itinerary, in that provider's terms. */
public record ProviderQuote(MockItinerary itinerary, String offerId, BigDecimal amount, String currency,
                            String cabin, int checkedBags, boolean refundable) {
}
