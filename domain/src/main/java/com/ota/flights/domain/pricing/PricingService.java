package com.ota.flights.domain.pricing;

import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.Money;
import com.ota.flights.domain.model.ProviderOffer;

import java.util.Objects;

/**
 * The single place where OTA markup is applied (ADR-0003):
 * <pre>
 *   baseSell = base x rate                    (full precision)
 *   final    = round(baseSell x (1 + markup)) (HALF_UP, minor units)  -- the only rounding of the result
 *   base     = round(baseSell)                (display)
 *   markup   = final - base                   (so base + markup == final)
 * </pre>
 * Input is always a {@link ProviderOffer} (a base price), never a {@link FlightOffer}: there is no way
 * to apply the markup on top of an already marked-up price, so re-processing is idempotent.
 */
public final class PricingService {

    private final PricingPolicy policy;
    private final CurrencyConverter converter;

    public PricingService(PricingPolicy policy, ExchangeRates exchangeRates) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.converter = new CurrencyConverter(Objects.requireNonNull(exchangeRates, "exchangeRates"));
    }

    /**
     * @param winner     the cheapest valid offer of its group
     * @param offerCount how many distinct provider offers competed for the group (>= 1)
     * @throws UnsupportedCurrencyException if the offer's currency cannot be converted
     */
    public FlightOffer price(ProviderOffer winner, int offerCount) {
        Objects.requireNonNull(winner, "winner");
        if (offerCount < 1) {
            throw new IllegalArgumentException("offerCount must be >= 1");
        }
        Money baseSell = converter.convert(winner.basePrice(), policy.sellingCurrency());
        Money finalPrice = baseSell.multiply(policy.markupFactor()).roundedToMinorUnits();
        Money base = baseSell.roundedToMinorUnits();
        Money markup = finalPrice.minus(base);
        return new FlightOffer(winner.groupKey().offerId(), winner, base, markup, finalPrice, offerCount);
    }

    public PricingPolicy policy() {
        return policy;
    }
}
