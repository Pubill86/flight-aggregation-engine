package com.ota.flights.mock.api;

import com.ota.flights.mock.schedule.MockLeg;
import com.ota.flights.mock.schedule.ProviderQuote;

import java.time.format.DateTimeFormatter;
import java.util.stream.Collectors;

/** Mock-Gamma wire format: comma-separated lines, legs '|'-separated (docs/providers/README.md). */
public final class GammaCsvWriter {

    public static final String HEADER = "offer_id,base_price,currency,cabin,bags,refundable,segments";
    private static final DateTimeFormatter MINUTES = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mmXXX");

    private GammaCsvWriter() {
    }

    public static String line(ProviderQuote q) {
        String segments = q.itinerary().legs().stream().map(GammaCsvWriter::segment).collect(Collectors.joining("|"));
        return String.join(",", q.offerId(), q.amount().toPlainString(), q.currency(), q.cabin(),
                String.valueOf(q.checkedBags()), q.refundable() ? "Y" : "N", segments);
    }

    /** A deliberately broken line: missing columns and an unparsable price. */
    public static String malformed(ProviderQuote q) {
        return q.offerId() + ",N/A," + q.currency();
    }

    private static String segment(MockLeg l) {
        return l.carrier() + l.flightNumber() + ":" + l.from() + "-" + l.to() + ":"
                + l.departure().format(MINUTES) + "/" + l.arrival().format(MINUTES);
    }
}
