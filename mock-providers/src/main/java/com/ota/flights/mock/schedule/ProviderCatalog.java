package com.ota.flights.mock.schedule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Each provider sells ~70% of the shared schedule at its own price (0.95x-1.10x of the reference fare).
 * Beta quotes in USD. Alpha and Beta also sell a BUSINESS fare on ~20% of itineraries, which must not be
 * merged with the economy fare (ADR-0002). Quotes are deterministic so offer ids are stable across calls.
 */
public final class ProviderCatalog {

    /** EUR -> USD; the inverse of the engine's default USD -> EUR rate of 0.90. */
    static final BigDecimal EUR_TO_USD = new BigDecimal("1.1111");

    private ProviderCatalog() {
    }

    public static List<ProviderQuote> quotes(String provider, List<MockItinerary> schedule) {
        List<ProviderQuote> quotes = new ArrayList<>();
        for (MockItinerary itinerary : schedule) {
            long h = ScheduleGenerator.seed(provider + itinerary.key());
            if (Math.floorMod(h, 10) >= 7) {
                continue;
            }
            BigDecimal factor = BigDecimal.valueOf(95 + Math.floorMod(h >> 8, 16)).movePointLeft(2);
            BigDecimal eur = itinerary.basePriceEur().multiply(factor);
            quotes.add(quote(provider, itinerary, eur, "ECONOMY", Math.floorMod(h >> 16, 2), false));
            boolean sellsBusiness = !provider.equals("gamma") && Math.floorMod(ScheduleGenerator.seed(itinerary.key()), 5) == 0;
            if (sellsBusiness) {
                quotes.add(quote(provider, itinerary, eur.multiply(BigDecimal.valueOf(3)), "BUSINESS", 2, true));
            }
        }
        return quotes;
    }

    private static ProviderQuote quote(String provider, MockItinerary itinerary, BigDecimal eur, String cabin,
                                       int bags, boolean refundable) {
        boolean usd = provider.equals("beta");
        BigDecimal amount = (usd ? eur.multiply(EUR_TO_USD) : eur).setScale(2, RoundingMode.HALF_UP);
        String prefix = switch (provider) {
            case "alpha" -> "ALPHA-";
            case "beta" -> "BETA-";
            default -> "G-";
        };
        String id = prefix + Long.toHexString(ScheduleGenerator.seed(provider + itinerary.key() + cabin) & 0xFFFFFFFFFFL)
                .toUpperCase(Locale.ROOT);
        return new ProviderQuote(itinerary, id, amount, usd ? "USD" : "EUR", cabin, bags, refundable);
    }
}
