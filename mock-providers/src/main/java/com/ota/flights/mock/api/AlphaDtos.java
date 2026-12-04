package com.ota.flights.mock.api;

import com.ota.flights.mock.schedule.MockLeg;
import com.ota.flights.mock.schedule.ProviderQuote;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Mock-Alpha wire format: a raw JSON list (docs/providers/README.md). */
public final class AlphaDtos {

    private AlphaDtos() {
    }

    public record Offer(String offerId, Price price, String cabin, Integer checkedBags, Boolean refundable,
                        List<Segment> segments) {
    }

    public record Price(BigDecimal amount, String currency) {
    }

    public record Segment(String carrier, String flightNumber, String from, String to, String departure, String arrival) {
    }

    public static Offer from(ProviderQuote q) {
        List<Segment> segments = q.itinerary().legs().stream().map(AlphaDtos::segment).toList();
        return new Offer(q.offerId(), new Price(q.amount(), q.currency()), q.cabin(), q.checkedBags(), q.refundable(), segments);
    }

    private static Segment segment(MockLeg l) {
        return new Segment(l.carrier(), String.valueOf(l.flightNumber()), l.from(), l.to(),
                l.departure().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), l.arrival().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
    }
}
