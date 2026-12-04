package com.ota.flights.domain;

import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.CabinClass;
import com.ota.flights.domain.model.FareAttributes;
import com.ota.flights.domain.model.FlightLeg;
import com.ota.flights.domain.model.FlightNumber;
import com.ota.flights.domain.model.Itinerary;
import com.ota.flights.domain.model.Money;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;

/** Shared, deterministic test fixtures. */
public final class TestData {

    public static final Currency EUR = Currency.getInstance("EUR");
    public static final Currency USD = Currency.getInstance("USD");
    public static final Currency JPY = Currency.getInstance("JPY");
    public static final Currency GBP = Currency.getInstance("GBP");

    /** "Now" for every test: well before every fixture departure. */
    public static final Clock CLOCK = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);

    /** 2027-01-15 08:00 Madrid time. */
    public static final OffsetDateTime T0 = OffsetDateTime.parse("2027-01-15T08:00:00+01:00");

    private TestData() {
    }

    public static FlightLeg leg(String carrier, String number, String from, String to,
                                OffsetDateTime departure, Duration duration) {
        return new FlightLeg(new AirlineCode(carrier), new FlightNumber(number),
                new AirportCode(from), new AirportCode(to), departure, departure.plus(duration));
    }

    /** MAD → BCN, IB 3001, non-stop. */
    public static Itinerary direct() {
        return new Itinerary(List.of(leg("IB", "3001", "MAD", "BCN", T0, Duration.ofMinutes(75))));
    }

    /** MAD → LHR → JFK with a 90-minute connection. */
    public static Itinerary oneStop() {
        FlightLeg first = leg("IB", "3170", "MAD", "LHR", T0, Duration.ofMinutes(150));
        FlightLeg second = leg("BA", "117", "LHR", "JFK", first.arrival().plusMinutes(90), Duration.ofHours(8));
        return new Itinerary(List.of(first, second));
    }

    public static Money money(String amount, Currency currency) {
        return new Money(new BigDecimal(amount), currency);
    }

    public static Money eur(String amount) {
        return money(amount, EUR);
    }

    public static ProviderOffer offer(String provider, String offerId, Itinerary itinerary, Money price) {
        return offer(provider, offerId, itinerary, price, FareAttributes.economyBasic());
    }

    public static ProviderOffer offer(String provider, String offerId, Itinerary itinerary, Money price,
                                      FareAttributes fare) {
        return new ProviderOffer(new ProviderId(provider), offerId, itinerary, fare, price);
    }

    public static FareAttributes business() {
        return new FareAttributes(CabinClass.BUSINESS, 2, true);
    }
}
