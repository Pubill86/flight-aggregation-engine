package com.ota.flights.application;

import com.ota.flights.domain.aggregation.FlightAggregationService;
import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.FareAttributes;
import com.ota.flights.domain.model.FlightLeg;
import com.ota.flights.domain.model.FlightNumber;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.Itinerary;
import com.ota.flights.domain.model.Money;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.pricing.ExchangeRates;
import com.ota.flights.domain.pricing.FixedExchangeRates;
import com.ota.flights.domain.pricing.PricingPolicy;
import com.ota.flights.domain.pricing.PricingService;
import com.ota.flights.domain.validation.ValidationPolicy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;

/** Deterministic fixtures shared by the application tests. */
public final class Fixtures {

    public static final Currency EUR = Currency.getInstance("EUR");
    public static final Currency USD = Currency.getInstance("USD");
    public static final Clock CLOCK = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);
    public static final OffsetDateTime T0 = OffsetDateTime.parse("2027-01-15T08:00:00+01:00");
    public static final LocalDate DAY = LocalDate.of(2027, 1, 15);
    public static final ExchangeRates RATES = new FixedExchangeRates(EUR, Map.of(USD, new BigDecimal("0.90")));
    public static final ProviderId ALPHA = new ProviderId("mock-alpha");
    public static final ProviderId BETA = new ProviderId("mock-beta");
    public static final ProviderId GAMMA = new ProviderId("mock-gamma");
    public static final byte[] SECRET = "test-secret-0123456789-abcdefghij-XYZ".getBytes();

    private Fixtures() {
    }

    public static AirportCode airport(String code) {
        return new AirportCode(code);
    }

    public static FlightLeg leg(String carrier, String number, String from, String to, OffsetDateTime dep, Duration d) {
        return new FlightLeg(new AirlineCode(carrier), new FlightNumber(number), airport(from), airport(to), dep, dep.plus(d));
    }

    /** MAD -> BCN, given carrier/number, leaving {@code minutesAfterT0} after T0. */
    public static Itinerary madBcn(String carrier, String number, int minutesAfterT0) {
        return new Itinerary(List.of(leg(carrier, number, "MAD", "BCN", T0.plusMinutes(minutesAfterT0), Duration.ofMinutes(75))));
    }

    public static Itinerary madBcn() {
        return madBcn("IB", "3001", 0);
    }

    public static Itinerary madJfk() {
        FlightLeg first = leg("IB", "3170", "MAD", "LHR", T0, Duration.ofMinutes(150));
        FlightLeg second = leg("BA", "117", "LHR", "JFK", first.arrival().plusMinutes(90), Duration.ofHours(8));
        return new Itinerary(List.of(first, second));
    }

    public static Money eur(String amount) {
        return new Money(new BigDecimal(amount), EUR);
    }

    public static Money usd(String amount) {
        return new Money(new BigDecimal(amount), USD);
    }

    public static ProviderOffer offer(ProviderId provider, String id, Itinerary itinerary, Money price) {
        return new ProviderOffer(provider, id, itinerary, FareAttributes.economyBasic(), price);
    }

    public static FlightAggregationService aggregation() {
        return FlightAggregationService.create(ValidationPolicy.defaults(), PricingPolicy.defaults(EUR), RATES, CLOCK);
    }

    public static FlightOffer priced(ProviderOffer offer) {
        return new PricingService(PricingPolicy.defaults(EUR), RATES).price(offer, 1);
    }
}
