package com.ota.flights.mock.schedule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Deterministic schedule: the same route and date always yield the same itineraries, so the three providers
 * overlap and deduplication is observable. Seeded by route + date only.
 */
public final class ScheduleGenerator {

    private static final List<String> CARRIERS = List.of("IB", "VY", "UX", "BA", "AF", "LH", "KL", "TP", "UA", "DL");

    private final double dirtyRate;

    public ScheduleGenerator(double dirtyRate) {
        if (dirtyRate < 0 || dirtyRate > 1) {
            throw new IllegalArgumentException("dirtyRate must be within [0, 1]");
        }
        this.dirtyRate = dirtyRate;
    }

    public List<MockItinerary> generate(String origin, String destination, LocalDate date) {
        Random random = new Random(seed(origin + destination + date));
        int baseMinutes = 60 + new Random(seed(origin + destination)).nextInt(540); // route-stable flight time
        List<MockItinerary> result = new ArrayList<>();

        int directs = 6 + random.nextInt(5);
        for (int i = 0; i < directs; i++) {
            String carrier = CARRIERS.get(random.nextInt(CARRIERS.size()));
            int number = 100 + random.nextInt(8900);
            OffsetDateTime dep = local(origin, date, LocalTime.of(6, 0).plusMinutes(random.nextInt(16 * 60) / 5 * 5));
            MockLeg leg = leg(carrier, number, origin, destination, dep, baseMinutes + random.nextInt(30));
            result.add(itinerary(List.of(leg), price(baseMinutes, random), random));
        }

        for (String hub : Airports.HUBS) {
            if (hub.equals(origin) || hub.equals(destination) || random.nextInt(3) == 0) {
                continue;
            }
            for (int i = 0; i < 2 + random.nextInt(3); i++) {
                String carrier = CARRIERS.get(random.nextInt(CARRIERS.size()));
                int firstMinutes = 60 + random.nextInt(180);
                OffsetDateTime dep = local(origin, date, LocalTime.of(5, 30).plusMinutes(random.nextInt(14 * 60) / 5 * 5));
                MockLeg first = leg(carrier, 100 + random.nextInt(8900), origin, hub, dep, firstMinutes);
                OffsetDateTime connection = first.arrival().plusMinutes(60 + random.nextInt(24) * 5);
                MockLeg second = leg(CARRIERS.get(random.nextInt(CARRIERS.size())), 100 + random.nextInt(8900),
                        hub, destination, connection, baseMinutes + random.nextInt(60));
                result.add(itinerary(List.of(first, second), price(firstMinutes + baseMinutes, random), random));
            }
        }
        return List.copyOf(result);
    }

    private MockItinerary itinerary(List<MockLeg> legs, BigDecimal price, Random random) {
        List<MockLeg> finalLegs = legs;
        boolean dirty = random.nextDouble() < dirtyRate;
        if (dirty) {
            finalLegs = new ArrayList<>(legs);
            MockLeg last = finalLegs.getLast();
            if (legs.size() > 1) { // broken connection: the next leg departs from another airport
                finalLegs.set(finalLegs.size() - 1, new MockLeg(last.carrier(), last.flightNumber(), "ZZZ", last.to(),
                        last.departure(), last.arrival()));
            } else {               // dead leg: arrives when it departs
                finalLegs.set(0, new MockLeg(last.carrier(), last.flightNumber(), last.from(), last.to(),
                        last.departure(), last.departure()));
            }
        }
        StringBuilder key = new StringBuilder();
        finalLegs.forEach(l -> key.append(l.carrier()).append(l.flightNumber()).append(l.departure().toInstant()));
        return new MockItinerary(Integer.toHexString(key.toString().hashCode()), List.copyOf(finalLegs), price, dirty);
    }

    private static MockLeg leg(String carrier, int number, String from, String to, OffsetDateTime dep, int minutes) {
        OffsetDateTime arrivalUtc = dep.plusMinutes(minutes);
        OffsetDateTime arrival = arrivalUtc.atZoneSameInstant(Airports.zone(to)).toOffsetDateTime();
        return new MockLeg(carrier, number, from, to, dep, arrival);
    }

    private static OffsetDateTime local(String airport, LocalDate date, LocalTime time) {
        return ZonedDateTime.of(date, time, Airports.zone(airport)).toOffsetDateTime();
    }

    private static BigDecimal price(int minutes, Random random) {
        double eur = 35 + minutes * 0.55 + random.nextInt(120);
        return BigDecimal.valueOf(eur).setScale(2, RoundingMode.HALF_UP);
    }

    static long seed(String text) {
        long h = 1125899906842597L;
        for (int i = 0; i < text.length(); i++) {
            h = 31 * h + text.charAt(i);
        }
        return h;
    }
}
