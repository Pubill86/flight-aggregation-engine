package com.ota.flights.domain.model;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** An ordered, non-empty sequence of flight legs from origin to final destination. */
public record Itinerary(List<FlightLeg> legs) {

    public Itinerary {
        Objects.requireNonNull(legs, "legs");
        legs = List.copyOf(legs); // immutable; rejects null elements
        if (legs.isEmpty()) {
            throw new IllegalArgumentException("An itinerary needs at least one leg");
        }
    }

    public AirportCode origin() {
        return legs.getFirst().origin();
    }

    public AirportCode destination() {
        return legs.getLast().destination();
    }

    /** Local date at the origin airport: what a traveller searches for. */
    public LocalDate departureDate() {
        return legs.getFirst().departure().toLocalDate();
    }

    public int stops() {
        return legs.size() - 1;
    }

    /** Distinct carriers in travel order. */
    public List<AirlineCode> carriers() {
        LinkedHashSet<AirlineCode> carriers = new LinkedHashSet<>();
        legs.forEach(leg -> carriers.add(leg.carrier()));
        return List.copyOf(carriers);
    }

    public boolean isOperatedBy(AirlineCode carrier) {
        return legs.stream().anyMatch(leg -> leg.carrier().equals(carrier));
    }

    /** Ground time between consecutive legs; may be negative for broken data. */
    public List<Duration> layovers() {
        List<Duration> layovers = new ArrayList<>(legs.size() - 1);
        for (int i = 1; i < legs.size(); i++) {
            layovers.add(Duration.between(legs.get(i - 1).arrival(), legs.get(i).departure()));
        }
        return List.copyOf(layovers);
    }

    public Duration totalDuration() {
        return Duration.between(legs.getFirst().departure(), legs.getLast().arrival());
    }

    public ItineraryFingerprint fingerprint() {
        return ItineraryFingerprint.of(this);
    }
}
