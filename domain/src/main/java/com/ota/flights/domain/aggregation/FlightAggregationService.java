package com.ota.flights.domain.aggregation;

import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.pricing.CurrencyConverter;
import com.ota.flights.domain.pricing.ExchangeRates;
import com.ota.flights.domain.pricing.PricingPolicy;
import com.ota.flights.domain.pricing.PricingService;
import com.ota.flights.domain.pricing.RatesSnapshot;
import com.ota.flights.domain.validation.ItineraryValidator;
import com.ota.flights.domain.validation.OfferValidator;
import com.ota.flights.domain.validation.ValidationPolicy;
import com.ota.flights.domain.validation.ValidationResult;
import com.ota.flights.domain.validation.Violation;
import com.ota.flights.domain.validation.ViolationCode;

import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Domain façade for the core business flow of the brief:
 * <ol>
 *   <li>collapse re-quotes of the same provider offer id in the batch (last occurrence wins);</li>
 *   <li>validate every provider offer (dead legs, invalid connections, price, currency);</li>
 *   <li>deduplicate identical itineraries+fares and select the cheapest;</li>
 *   <li>apply the OTA markup exactly once to each winner.</li>
 * </ol>
 * Each run reads exchange rates through one {@link RatesSnapshot}, so validation, selection and pricing
 * agree even if the rate source is refreshed meanwhile (ADR-0003 §7). Deterministic and thread-safe:
 * all per-run state is local to {@link #aggregate(List)}.
 */
public final class FlightAggregationService {

    private final ItineraryValidator itineraryValidator;
    private final PricingPolicy pricingPolicy;
    private final ExchangeRates exchangeRates;
    private final Clock clock;

    public FlightAggregationService(ValidationPolicy validationPolicy, PricingPolicy pricingPolicy,
                                    ExchangeRates exchangeRates, Clock clock) {
        this.itineraryValidator = new ItineraryValidator(Objects.requireNonNull(validationPolicy, "validationPolicy"));
        this.pricingPolicy = Objects.requireNonNull(pricingPolicy, "pricingPolicy");
        this.exchangeRates = Objects.requireNonNull(exchangeRates, "exchangeRates");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public static FlightAggregationService create(ValidationPolicy validationPolicy, PricingPolicy pricingPolicy,
                                                  ExchangeRates exchangeRates, Clock clock) {
        return new FlightAggregationService(validationPolicy, pricingPolicy, exchangeRates, clock);
    }

    public AggregationResult aggregate(List<ProviderOffer> offers) {
        Objects.requireNonNull(offers, "offers");
        RatesSnapshot rates = RatesSnapshot.of(exchangeRates);
        var validator = new OfferValidator(itineraryValidator, rates, pricingPolicy.sellingCurrency(), clock);
        var selector = new CheapestOfferSelector(new CurrencyConverter(rates), pricingPolicy.sellingCurrency());
        var pricing = new PricingService(pricingPolicy, rates);

        List<ProviderOffer> latest = latestQuotePerProviderOffer(offers);
        int superseded = offers.size() - latest.size();

        List<ProviderOffer> valid = new ArrayList<>(latest.size());
        List<RejectedOffer> rejected = new ArrayList<>();
        Map<ViolationCode, Long> reasons = new EnumMap<>(ViolationCode.class);
        for (ProviderOffer offer : latest) {
            ValidationResult result = validator.validate(offer);
            if (result.isValid()) {
                valid.add(offer);
            } else {
                rejected.add(new RejectedOffer(offer, result));
                result.violations().stream().map(Violation::code).distinct()
                        .forEach(code -> reasons.merge(code, 1L, Long::sum));
            }
        }

        List<SelectedOffer> selected = selector.select(valid);
        List<FlightOffer> priced = selected.stream()
                .map(s -> pricing.price(s.winner(), s.offerCount()))
                .toList();

        var stats = new AggregationStats(offers.size(), rejected.size(),
                superseded + valid.size() - selected.size(), priced.size(), reasons);
        return new AggregationResult(priced, rejected, stats, rates.version());
    }

    /**
     * A provider offer id identifies one quote; if it appears several times in a batch (a re-quote or
     * redelivery), the last occurrence is the current one. Keeps first-seen position for stability.
     */
    private static List<ProviderOffer> latestQuotePerProviderOffer(List<ProviderOffer> offers) {
        Map<String, ProviderOffer> latest = new LinkedHashMap<>();
        for (ProviderOffer offer : offers) {
            latest.put(offer.provider().value() + '\u0000' + offer.providerOfferId(), offer);
        }
        return List.copyOf(latest.values());
    }
}
