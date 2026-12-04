package com.ota.flights.application.contract;

import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.domain.model.AirlineCode;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.search.SearchCriteria;
import com.ota.flights.domain.search.SearchCursor;
import com.ota.flights.domain.search.SortOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.T0;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.madJfk;
import static com.ota.flights.application.Fixtures.offer;
import static com.ota.flights.application.Fixtures.priced;
import static org.assertj.core.api.Assertions.assertThat;

/** Behaviour every {@link FlightOfferRepository} must have: the search read model (ADR-0004, ADR-0005 rev 3). */
public abstract class FlightOfferRepositoryContract {

    private static final Instant BEFORE_ALL = T0.toInstant().minus(Duration.ofDays(1));

    protected abstract FlightOfferRepository repository();

    /** Seven MAD-BCN offers with two equal prices (id tie-break) and two carriers, plus one MAD-JFK offer. */
    private List<FlightOffer> seed() {
        List<FlightOffer> offers = new ArrayList<>();
        String[] prices = {"50", "70", "70", "90", "110", "130", "150"};
        for (int i = 0; i < prices.length; i++) {
            String carrier = i % 2 == 0 ? "IB" : "VY";
            offers.add(priced(offer(i % 2 == 0 ? ALPHA : BETA, "O" + i, madBcn(carrier, String.valueOf(100 + i), 10 * i),
                    eur(prices[i]))));
        }
        offers.add(priced(offer(ALPHA, "J1", madJfk(), eur("10"))));
        repository().upsertAll(offers, 1);
        return offers;
    }

    private static SearchCriteria.Builder madBcnOn(SortOrder sort) {
        return SearchCriteria.builder().origin(airport("MAD")).destination(airport("BCN")).departureDate(DAY).sort(sort);
    }

    @Test
    @DisplayName("offers round-trip exactly by id, singly and in bulk; deleteByIds removes them")
    void roundTrip() {
        List<FlightOffer> offers = seed();
        FlightOffer first = offers.getFirst();

        assertThat(repository().findById(first.id())).contains(first);
        assertThat(repository().findByIds(List.of(first.id(), offers.get(1).id()))).containsExactlyInAnyOrder(first, offers.get(1));
        repository().deleteByIds(List.of(first.id()));
        assertThat(repository().findById(first.id())).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(SortOrder.class)
    @DisplayName("walking every keyset page returns the route's offers exactly once, in sort order with id tie-break")
    void keysetWalk(SortOrder sort) {
        List<FlightOffer> expected = seed().stream().filter(o -> o.itinerary().destination().equals(airport("BCN")))
                .sorted(sort.comparator()).toList();

        List<FlightOffer> walked = new ArrayList<>();
        SearchCriteria criteria = madBcnOn(sort).pageSize(3).build();
        while (true) {
            List<FlightOffer> page = repository().search(criteria, BEFORE_ALL, 3);
            walked.addAll(page);
            if (page.size() < 3) {
                break;
            }
            criteria = criteria.withCursor(SearchCursor.after(page.getLast(), sort));
        }
        assertThat(walked).containsExactlyElementsOf(expected);
    }

    @Test
    @DisplayName("filters: maxPrice is inclusive, carrier matches the marketing carrier of every leg, departed offers excluded")
    void filters() {
        seed();
        assertThat(repository().search(madBcnOn(SortOrder.PRICE_ASC).maxPrice(eur("73.50")).build(), BEFORE_ALL, 50))
                .extracting(o -> o.finalPrice().amount().toPlainString()).containsExactly("52.50", "73.50", "73.50");
        assertThat(repository().search(madBcnOn(SortOrder.PRICE_ASC).carrier(new AirlineCode("VY")).build(), BEFORE_ALL, 50))
                .hasSize(3).allMatch(o -> o.itinerary().legs().stream().allMatch(l -> l.carrier().value().equals("VY")));
        Instant afterFirstThree = T0.toInstant().plus(Duration.ofMinutes(25));
        assertThat(repository().search(madBcnOn(SortOrder.PRICE_ASC).build(), afterFirstThree, 50)).hasSize(4);
        assertThat(repository().search(madBcnOn(SortOrder.PRICE_ASC).build(), BEFORE_ALL, 2)).hasSize(2);
    }

    @Test
    @DisplayName("an absent filter matches everything; another date matches nothing")
    void wildcards() {
        seed();
        assertThat(repository().search(SearchCriteria.builder().build(), BEFORE_ALL, 50)).hasSize(8);
        assertThat(repository().search(madBcnOn(SortOrder.PRICE_ASC).departureDate(DAY.plusDays(1)).build(), BEFORE_ALL, 50))
                .isEmpty();
    }

    @Test
    @DisplayName("rates versions: upsert records it, stamping updates it, and outdated ids are paged by id")
    void ratesVersions() {
        List<FlightOffer> offers = seed();
        List<FlightOfferId> ids = offers.stream().map(FlightOffer::id)
                .sorted(Comparator.comparing(FlightOfferId::toString)).toList();

        assertThat(repository().findIdsToReprice(1, null, 50)).isEmpty();
        List<FlightOfferId> page1 = repository().findIdsToReprice(2, null, 3);
        assertThat(page1).containsExactlyElementsOf(ids.subList(0, 3));
        assertThat(repository().findIdsToReprice(2, page1.getLast(), 50)).containsExactlyElementsOf(ids.subList(3, ids.size()));

        repository().stampRatesVersion(ids.subList(0, 3), 2);
        repository().upsertAll(List.of(offers.getLast()), 2);
        assertThat(repository().findIdsToReprice(2, null, 50)).doesNotContainAnyElementsOf(ids.subList(0, 3))
                .doesNotContain(offers.getLast().id()).hasSize(ids.size() - 4);
    }
}
