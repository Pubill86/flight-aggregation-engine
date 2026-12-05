package com.ota.flights.mock;

import com.ota.flights.mock.schedule.MockItinerary;
import com.ota.flights.mock.schedule.MockLeg;
import com.ota.flights.mock.schedule.ProviderCatalog;
import com.ota.flights.mock.schedule.ProviderQuote;
import com.ota.flights.mock.schedule.ScheduleGenerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Mock schedule and provider catalogs")
class ScheduleAndCatalogTest {

    private static final LocalDate DAY = LocalDate.of(2027, 1, 15);
    private final ScheduleGenerator clean = new ScheduleGenerator(0.0);

    @Test
    @DisplayName("the schedule is deterministic per route and date, and differs between dates")
    void deterministic() {
        assertThat(clean.generate("MAD", "JFK", DAY)).isEqualTo(clean.generate("MAD", "JFK", DAY));
        assertThat(clean.generate("MAD", "JFK", DAY)).isNotEqualTo(clean.generate("MAD", "JFK", DAY.plusDays(1)));
    }

    @Test
    @DisplayName("clean itineraries are valid: positive durations, chained legs, connections of 60-180 min, local offsets")
    void cleanItinerariesAreValid() {
        for (MockItinerary it : clean.generate("MAD", "JFK", DAY)) {
            List<MockLeg> legs = it.legs();
            assertThat(legs.getFirst().from()).isEqualTo("MAD");
            assertThat(legs.getLast().to()).isEqualTo("JFK");
            assertThat(legs.getFirst().departure().getOffset().getTotalSeconds()).isEqualTo(3600); // Madrid winter time
            assertThat(legs.getLast().arrival().getOffset().getTotalSeconds()).isEqualTo(-5 * 3600); // New York
            for (MockLeg leg : legs) {
                assertThat(Duration.between(leg.departure(), leg.arrival())).isPositive();
            }
            for (int i = 1; i < legs.size(); i++) {
                assertThat(legs.get(i).from()).isEqualTo(legs.get(i - 1).to());
                assertThat(Duration.between(legs.get(i - 1).arrival(), legs.get(i).departure()))
                        .isBetween(Duration.ofMinutes(60), Duration.ofMinutes(180));
            }
            assertThat(it.dirty()).isFalse();
        }
    }

    @Test
    @DisplayName("dirty itineraries are produced at the configured rate and are really invalid")
    void dirty() {
        ScheduleGenerator allDirty = new ScheduleGenerator(1.0);
        List<MockItinerary> schedule = allDirty.generate("MAD", "JFK", DAY);
        assertThat(schedule).isNotEmpty().allMatch(MockItinerary::dirty);
        assertThat(schedule).allSatisfy(it -> {
            boolean deadLeg = it.legs().stream().anyMatch(l -> !l.arrival().isAfter(l.departure()));
            boolean broken = it.legs().size() > 1 && !it.legs().get(1).from().equals(it.legs().get(0).to());
            assertThat(deadLeg || broken).isTrue();
        });
    }

    @Test
    @DisplayName("providers overlap (dedup is observable) but each sells only part of the schedule")
    void overlap() {
        List<MockItinerary> schedule = clean.generate("MAD", "JFK", DAY);
        Set<String> alpha = keys(ProviderCatalog.quotes("alpha", schedule));
        Set<String> beta = keys(ProviderCatalog.quotes("beta", schedule));
        Set<String> gamma = keys(ProviderCatalog.quotes("gamma", schedule));
        Set<String> shared = new HashSet<>(alpha);
        shared.retainAll(beta);
        assertThat(shared).isNotEmpty();
        assertThat(alpha.size()).isLessThan(schedule.size());
        assertThat(gamma).isNotEmpty();
    }

    @Test
    @DisplayName("Beta quotes in USD, the others in EUR; offer ids are stable and provider-prefixed")
    void currenciesAndIds() {
        List<MockItinerary> schedule = clean.generate("MAD", "JFK", DAY);
        assertThat(ProviderCatalog.quotes("beta", schedule)).allMatch(q -> q.currency().equals("USD") && q.offerId().startsWith("BETA-"));
        assertThat(ProviderCatalog.quotes("alpha", schedule)).allMatch(q -> q.currency().equals("EUR") && q.offerId().startsWith("ALPHA-"));
        assertThat(ProviderCatalog.quotes("gamma", schedule)).allMatch(q -> q.offerId().startsWith("G-"));
        assertThat(ProviderCatalog.quotes("alpha", schedule)).isEqualTo(ProviderCatalog.quotes("alpha", schedule));
    }

    @Test
    @DisplayName("some itineraries are also sold as a BUSINESS fare with a distinct offer id")
    void businessFares() {
        List<ProviderQuote> quotes = ProviderCatalog.quotes("alpha", clean.generate("MAD", "JFK", DAY));
        assertThat(quotes).anyMatch(q -> q.cabin().equals("BUSINESS"));
        assertThat(quotes.stream().map(ProviderQuote::offerId)).doesNotHaveDuplicates();
    }

    private static Set<String> keys(List<ProviderQuote> quotes) {
        return quotes.stream().map(q -> q.itinerary().key()).collect(Collectors.toSet());
    }
}
