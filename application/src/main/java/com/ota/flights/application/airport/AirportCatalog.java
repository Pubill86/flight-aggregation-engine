package com.ota.flights.application.airport;

import com.ota.flights.application.port.in.ListAirportsUseCase;
import com.ota.flights.domain.model.AirportCode;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * The airports accepted as origin or destination (configuration {@code flights.airports}). Aggregation and search
 * reject any other airport with 400, so a route outside the list fails fast. An empty catalog is unrestricted: every
 * well-formed code is accepted.
 */
public final class AirportCatalog implements ListAirportsUseCase {

    /** Field error for an airport outside the catalog. */
    public static final String UNSUPPORTED = "is not a supported airport";

    private static final AirportCatalog UNRESTRICTED = new AirportCatalog(List.of());

    private final List<AirportCode> airports;
    private final Set<AirportCode> lookup;

    private AirportCatalog(List<AirportCode> airports) {
        this.airports = airports;
        this.lookup = Set.copyOf(airports);
    }

    /**
     * @throws IllegalArgumentException if a code is not a three-letter IATA code
     */
    public static AirportCatalog of(Collection<String> codes) {
        Objects.requireNonNull(codes, "codes");
        if (codes.isEmpty()) {
            return UNRESTRICTED;
        }
        Set<AirportCode> sorted = new TreeSet<>(Comparator.comparing(AirportCode::value));
        codes.forEach(code -> sorted.add(new AirportCode(code)));
        return new AirportCatalog(List.copyOf(sorted));
    }

    public static AirportCatalog unrestricted() {
        return UNRESTRICTED;
    }

    public boolean isSupported(AirportCode airport) {
        Objects.requireNonNull(airport, "airport");
        return lookup.isEmpty() || lookup.contains(airport);
    }

    @Override
    public List<AirportCode> airports() {
        return airports;
    }
}
