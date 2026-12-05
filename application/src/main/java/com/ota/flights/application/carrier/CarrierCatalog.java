package com.ota.flights.application.carrier;

import com.ota.flights.application.port.in.ListCarriersUseCase;
import com.ota.flights.domain.model.AirlineCode;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * The carriers accepted as a search filter (configuration {@code flights.carriers}). Search rejects any other carrier
 * with 400. An empty catalog is unrestricted: every well-formed code is accepted.
 */
public final class CarrierCatalog implements ListCarriersUseCase {

    /** Field error for a carrier outside the catalog. */
    public static final String UNSUPPORTED = "is not a supported carrier";

    private static final CarrierCatalog UNRESTRICTED = new CarrierCatalog(List.of());

    private final List<AirlineCode> carriers;
    private final Set<AirlineCode> lookup;

    private CarrierCatalog(List<AirlineCode> carriers) {
        this.carriers = carriers;
        this.lookup = Set.copyOf(carriers);
    }

    /**
     * @throws IllegalArgumentException if a code is not a two-character IATA airline code
     */
    public static CarrierCatalog of(Collection<String> codes) {
        Objects.requireNonNull(codes, "codes");
        if (codes.isEmpty()) {
            return UNRESTRICTED;
        }
        Set<AirlineCode> sorted = new TreeSet<>(Comparator.comparing(AirlineCode::value));
        codes.forEach(code -> sorted.add(new AirlineCode(code)));
        return new CarrierCatalog(List.copyOf(sorted));
    }

    public static CarrierCatalog unrestricted() {
        return UNRESTRICTED;
    }

    public boolean isSupported(AirlineCode carrier) {
        Objects.requireNonNull(carrier, "carrier");
        return lookup.isEmpty() || lookup.contains(carrier);
    }

    @Override
    public List<AirlineCode> carriers() {
        return carriers;
    }
}
