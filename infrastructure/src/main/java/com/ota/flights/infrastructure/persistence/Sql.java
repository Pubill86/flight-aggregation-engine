package com.ota.flights.infrastructure.persistence;

import com.ota.flights.application.port.out.ProviderOfferKey;
import com.ota.flights.domain.model.OfferGroupKey;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;

/** Parameter conversions shared by the JDBC adapters (the PostgreSQL driver binds Java arrays as SQL arrays). */
final class Sql {

    private Sql() {
    }

    static OffsetDateTime ts(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /** As text: the driver binds String[] reliably; SQL casts it with ::uuid[]. */
    static String[] groupIds(Collection<OfferGroupKey> groups) {
        return groups.stream().map(g -> g.offerId().toString()).distinct().toArray(String[]::new);
    }

    static String[] providers(Collection<ProviderOfferKey> keys) {
        return keys.stream().map(k -> k.provider().value()).toArray(String[]::new);
    }

    static String[] offerIds(Collection<ProviderOfferKey> keys) {
        return keys.stream().map(ProviderOfferKey::providerOfferId).toArray(String[]::new);
    }
}
