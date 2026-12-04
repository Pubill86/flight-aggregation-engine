package com.ota.flights.infrastructure.provider;

import com.ota.flights.application.port.out.ProviderQuery;
import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.ProviderOffer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Collects one response's offers. A record that cannot be turned into a {@link ProviderOffer} (missing field,
 * unparsable number or time, timestamp without offset, invalid code) or that is not on the queried route is
 * counted as malformed and skipped; the rest of the response is kept (docs/providers/README.md, ADR-0005 rev 3).
 * Invalid business data (a dead leg) is not malformed: the domain's validation reports it later.
 */
final class OfferCollector {

    private static final Logger LOG = Logger.getLogger(OfferCollector.class.getName());

    private final String provider;
    private final RouteKey route;
    private final List<ProviderOffer> offers = new ArrayList<>();
    private int malformed;

    OfferCollector(String provider, ProviderQuery query) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.route = new RouteKey(query.origin(), query.destination(), query.departureDate());
    }

    void add(Supplier<ProviderOffer> record) {
        ProviderOffer offer;
        try {
            offer = record.get();
        } catch (RuntimeException e) {
            malformed++;
            LOG.fine(() -> provider + ": malformed record skipped: " + e);
            return;
        }
        if (!RouteKey.of(offer).equals(route)) {
            malformed++;
            LOG.fine(() -> provider + ": offer " + offer.providerOfferId() + " is off route " + route.asKey());
            return;
        }
        offers.add(offer);
    }

    void malformed() {
        malformed++;
    }

    ProviderResponse response() {
        return new ProviderResponse(offers, malformed);
    }
}
