package com.ota.flights.domain.aggregation;

import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderOffer;
import com.ota.flights.domain.pricing.CurrencyConverter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deduplicates offers by {@link OfferGroupKey} and keeps the cheapest of each group (ADR-0002).
 * Prices are compared in the selling currency; ties break on (providerId, providerOfferId), so the
 * result is independent of input order. Expects already-validated offers.
 */
public final class CheapestOfferSelector {

    private final CurrencyConverter converter;
    private final Currency sellingCurrency;

    public CheapestOfferSelector(CurrencyConverter converter, Currency sellingCurrency) {
        this.converter = Objects.requireNonNull(converter, "converter");
        this.sellingCurrency = Objects.requireNonNull(sellingCurrency, "sellingCurrency");
    }

    public List<SelectedOffer> select(List<ProviderOffer> offers) {
        Objects.requireNonNull(offers, "offers");
        Map<OfferGroupKey, Group> groups = new HashMap<>();
        for (ProviderOffer offer : offers) {
            Candidate candidate = new Candidate(offer, converter.convert(offer.basePrice(), sellingCurrency).amount());
            groups.computeIfAbsent(offer.groupKey(), k -> new Group()).accept(candidate);
        }
        List<SelectedOffer> selected = new ArrayList<>(groups.size());
        groups.forEach((key, group) -> selected.add(new SelectedOffer(key, group.best.offer(), group.sources.size())));
        selected.sort(Comparator.comparing(s -> s.key().canonicalForm()));
        return selected;
    }

    private record Candidate(ProviderOffer offer, BigDecimal comparablePrice) {

        static final Comparator<Candidate> CHEAPEST_FIRST = Comparator
                .comparing(Candidate::comparablePrice)
                .thenComparing(c -> c.offer().provider())
                .thenComparing(c -> c.offer().providerOfferId());
    }

    private static final class Group {
        private final Set<String> sources = new HashSet<>();
        private Candidate best;

        void accept(Candidate candidate) {
            // The same provider offer delivered twice counts once.
            sources.add(candidate.offer().provider().value() + '\u0000' + candidate.offer().providerOfferId());
            if (best == null || Candidate.CHEAPEST_FIRST.compare(candidate, best) < 0) {
                best = candidate;
            }
        }
    }
}
