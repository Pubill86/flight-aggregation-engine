package com.ota.flights.mock.schedule;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/** Time zones of the airports the mock knows; unknown airports are treated as UTC. */
public final class Airports {

    private static final Map<String, ZoneId> ZONES = Map.ofEntries(
            Map.entry("MAD", ZoneId.of("Europe/Madrid")), Map.entry("BCN", ZoneId.of("Europe/Madrid")),
            Map.entry("PMI", ZoneId.of("Europe/Madrid")), Map.entry("LIS", ZoneId.of("Europe/Lisbon")),
            Map.entry("LHR", ZoneId.of("Europe/London")), Map.entry("CDG", ZoneId.of("Europe/Paris")),
            Map.entry("FRA", ZoneId.of("Europe/Berlin")), Map.entry("AMS", ZoneId.of("Europe/Amsterdam")),
            Map.entry("FCO", ZoneId.of("Europe/Rome")), Map.entry("ZRH", ZoneId.of("Europe/Zurich")),
            Map.entry("JFK", ZoneId.of("America/New_York")), Map.entry("MIA", ZoneId.of("America/New_York")),
            Map.entry("LAX", ZoneId.of("America/Los_Angeles")), Map.entry("DXB", ZoneId.of("Asia/Dubai")),
            Map.entry("GRU", ZoneId.of("America/Sao_Paulo")), Map.entry("MEX", ZoneId.of("America/Mexico_City")));

    /** Connection airports of the one-stop itineraries; a hub equal to the origin or destination is skipped. */
    static final List<String> HUBS = List.of("MAD", "LHR", "CDG", "FRA", "AMS", "LIS");

    private Airports() {
    }

    public static ZoneId zone(String iata) {
        return ZONES.getOrDefault(iata, ZoneOffset.UTC);
    }
}
