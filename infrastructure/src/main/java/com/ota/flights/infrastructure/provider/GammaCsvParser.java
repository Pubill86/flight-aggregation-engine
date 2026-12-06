package com.ota.flights.infrastructure.provider;

import com.ota.flights.application.port.out.ProviderQuery;
import com.ota.flights.application.port.out.ProviderResponse;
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
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mock-Gamma: a CSV stream consumed line by line (docs/providers/README.md). Create one {@link Stream} per
 * response: the header must come first; every later line is one offer, and a broken line is counted and skipped
 * without affecting the rest of the stream.
 */
public final class GammaCsvParser {

    static final String HEADER = "offer_id,base_price,currency,cabin,bags,refundable,segments";
    private static final Pattern LEG = Pattern.compile("([A-Z0-9]{2})(\\d{1,4}[A-Z]?):([A-Z]{3})-([A-Z]{3}):([^/]+)/(.+)");

    /** The body limit of the buffered providers: a streamed answer is held in memory too, as parsed offers. */
    static final long DEFAULT_MAX_BYTES = ProviderClients.MAX_BODY_BYTES;

    private final ProviderId provider;
    private final long maxBytes;

    public GammaCsvParser(ProviderId provider) {
        this(provider, DEFAULT_MAX_BYTES);
    }

    GammaCsvParser(ProviderId provider, long maxBytes) {
        this.provider = provider;
        this.maxBytes = maxBytes;
    }

    public Stream stream(ProviderQuery query) {
        return new Stream(query);
    }

    /** Convenience for a fully buffered body. */
    public ProviderResponse parse(String body, ProviderQuery query) {
        Stream stream = stream(query);
        (body == null ? "" : body).lines().forEach(stream::accept);
        return stream.finish();
    }

    /** Parsing state of one response. */
    public final class Stream {
        private final OfferCollector collector;
        private boolean headerSeen;
        private long bytesRead;

        private Stream(ProviderQuery query) {
            this.collector = new OfferCollector(provider.value(), query);
        }

        /** @throws ProviderProtocolException once the answer exceeds the size limit (a runaway stream) */
        public Stream accept(String rawLine) {
            bytesRead += rawLine.length() + 1; // characters plus the line break: a lower bound of the bytes
            if (bytesRead > maxBytes) {
                throw new ProviderProtocolException(provider + " answered more than " + maxBytes + " bytes");
            }
            String line = rawLine.strip();
            if (line.isEmpty()) {
                return this;
            }
            if (!headerSeen) {
                if (!HEADER.equals(line)) {
                    throw new ProviderProtocolException(provider + " answered CSV without the expected header");
                }
                headerSeen = true;
                return this;
            }
            collector.add(() -> offer(line));
            return this;
        }

        public ProviderResponse finish() {
            if (!headerSeen) {
                throw new ProviderProtocolException(provider + " answered an empty body (not even a header)");
            }
            return collector.response();
        }
    }

    private ProviderOffer offer(String line) {
        String[] c = line.split(",", -1);
        if (c.length != 7) {
            throw new IllegalArgumentException("expected 7 columns, got " + c.length);
        }
        List<FlightLeg> legs = new ArrayList<>();
        for (String segment : c[6].split("\\|", -1)) {
            Matcher m = LEG.matcher(segment.strip());
            if (!m.matches()) {
                throw new IllegalArgumentException("bad segment " + segment);
            }
            legs.add(new FlightLeg(new AirlineCode(m.group(1)), new FlightNumber(m.group(2)), new AirportCode(m.group(3)),
                    new AirportCode(m.group(4)), OffsetDateTime.parse(m.group(5)), OffsetDateTime.parse(m.group(6))));
        }
        boolean refundable = switch (c[5].strip()) {
            case "Y" -> true;
            case "N" -> false;
            default -> throw new IllegalArgumentException("refundable must be Y/N");
        };
        return new ProviderOffer(provider, c[0], new Itinerary(legs),
                new FareAttributes(CabinClass.valueOf(c[3].strip()), Integer.parseInt(c[4].strip()), refundable),
                new Money(new BigDecimal(c[1].strip()), Currency.getInstance(c[2].strip())));
    }
}
