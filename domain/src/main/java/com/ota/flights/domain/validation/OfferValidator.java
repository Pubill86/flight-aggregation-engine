package com.ota.flights.domain.validation;

import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.pricing.ExchangeRates;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

import static com.ota.flights.domain.validation.ViolationCode.DEPARTED;
import static com.ota.flights.domain.validation.ViolationCode.INVALID_PRICE;
import static com.ota.flights.domain.validation.ViolationCode.UNSUPPORTED_CURRENCY;

/** Validates a provider offer: itinerary rules plus price, currency and departure-in-the-future. */
public final class OfferValidator {

    private final ItineraryValidator itineraryValidator;
    private final ExchangeRates exchangeRates;
    private final Currency sellingCurrency;
    private final Clock clock;

    public OfferValidator(ItineraryValidator itineraryValidator, ExchangeRates exchangeRates,
                          Currency sellingCurrency, Clock clock) {
        this.itineraryValidator = Objects.requireNonNull(itineraryValidator, "itineraryValidator");
        this.exchangeRates = Objects.requireNonNull(exchangeRates, "exchangeRates");
        this.sellingCurrency = Objects.requireNonNull(sellingCurrency, "sellingCurrency");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public ValidationResult validate(ProviderOffer offer) {
        Objects.requireNonNull(offer, "offer");
        List<Violation> violations = new ArrayList<>();

        if (offer.basePrice().isZero()) {
            violations.add(Violation.of(INVALID_PRICE, "base price is zero"));
        }
        Currency currency = offer.basePrice().currency();
        if (exchangeRates.rate(currency, sellingCurrency).isEmpty()) {
            violations.add(Violation.of(UNSUPPORTED_CURRENCY,
                    "no exchange rate from " + currency + " to " + sellingCurrency));
        }
        if (!offer.itinerary().legs().getFirst().departure().toInstant().isAfter(clock.instant())) {
            violations.add(Violation.of(DEPARTED, "first leg has already departed"));
        }

        return itineraryValidator.validate(offer.itinerary()).and(new ValidationResult(violations));
    }
}
