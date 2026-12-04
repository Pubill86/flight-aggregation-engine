package com.ota.flights.infrastructure.persistence;

import com.ota.flights.infrastructure.json.JsonCodec;
import com.ota.flights.application.port.out.ProviderOfferKey;
import com.ota.flights.application.port.out.ProviderOfferRepository;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.CabinClass;
import com.ota.flights.domain.model.FareAttributes;
import com.ota.flights.domain.model.ItineraryFingerprint;
import com.ota.flights.domain.model.Money;
import com.ota.flights.domain.model.OfferGroupKey;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.ota.flights.infrastructure.persistence.Sql.groupIds;
import static com.ota.flights.infrastructure.persistence.Sql.instant;
import static com.ota.flights.infrastructure.persistence.Sql.offerIds;
import static com.ota.flights.infrastructure.persistence.Sql.providers;
import static com.ota.flights.infrastructure.persistence.Sql.ts;

/**
 * PostgreSQL store of provider quotes. Group locks are transaction-scoped advisory locks keyed by the group's
 * offer id; every lock-scoped delete repeats the full predicate (write invariant, ADR-0005 rev 3).
 */
public class JdbcProviderOfferRepository implements ProviderOfferRepository {

    private static final String COLUMNS = "provider, provider_offer_id, legs, cabin, checked_bags, refundable, "
            + "base_amount, base_currency";
    /** Joins a key list given as two parallel arrays. */
    private static final String KEYS = "(provider, provider_offer_id) IN (SELECT * FROM unnest(:providers::text[], :ids::text[]))";

    private static final RowMapper<ProviderOffer> OFFER = (rs, n) -> new ProviderOffer(
            new ProviderId(rs.getString("provider")),
            rs.getString("provider_offer_id"),
            JsonCodec.itinerary(rs.getString("legs")),
            new FareAttributes(CabinClass.valueOf(rs.getString("cabin")), rs.getInt("checked_bags"), rs.getBoolean("refundable")),
            new Money(rs.getBigDecimal("base_amount"), Currency.getInstance(rs.getString("base_currency"))));

    private static final RowMapper<ProviderOfferKey> KEY = (rs, n) ->
            new ProviderOfferKey(new ProviderId(rs.getString("provider")), rs.getString("provider_offer_id"));

    private final JdbcClient jdbc;
    private final JdbcTemplate template;

    public JdbcProviderOfferRepository(JdbcClient jdbc, JdbcTemplate template) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.template = Objects.requireNonNull(template, "template");
    }

    /**
     * One lock per group, from the top 64 bits of its offer id (a SHA-256 prefix), taken in ascending order in a
     * single statement: unnest yields the array in order and the aggregate consumes it in that order.
     */
    @Override
    public void lockGroups(Collection<OfferGroupKey> groupKeys) {
        if (groupKeys.isEmpty()) {
            return;
        }
        Long[] lockIds = groupKeys.stream().map(PersistenceLocks::groupLockId).distinct().sorted().toArray(Long[]::new);
        jdbc.sql("SELECT count(pg_advisory_xact_lock(k)) FROM unnest(:locks::bigint[]) AS k")
                .param("locks", lockIds).query(Long.class).single();
    }

    @Override
    public List<ProviderOffer> findByGroupKeys(Collection<OfferGroupKey> groupKeys) {
        if (groupKeys.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM provider_offer WHERE group_id = ANY(:groups::uuid[]) "
                        + "ORDER BY provider, provider_offer_id")
                .param("groups", groupIds(groupKeys)).query(OFFER).list();
    }

    @Override
    public List<ProviderOffer> findByKeys(Collection<ProviderOfferKey> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM provider_offer WHERE " + KEYS + " ORDER BY provider, provider_offer_id")
                .param("providers", providers(keys)).param("ids", offerIds(keys)).query(OFFER).list();
    }

    @Override
    public Map<ProviderOfferKey, Instant> fetchedAtOf(Collection<ProviderOfferKey> keys) {
        Map<ProviderOfferKey, Instant> result = new LinkedHashMap<>();
        if (keys.isEmpty()) {
            return result;
        }
        jdbc.sql("SELECT provider, provider_offer_id, fetched_at FROM provider_offer WHERE " + KEYS)
                .param("providers", providers(keys)).param("ids", offerIds(keys))
                .query(rs -> {
                    result.put(KEY.mapRow(rs, 0), instant(rs, "fetched_at"));
                });
        return result;
    }

    @Override
    public List<ProviderOfferKey> findKeysByProviderAndRoute(ProviderId provider, RouteKey route, Instant olderThan) {
        return jdbc.sql("""
                        SELECT provider, provider_offer_id FROM provider_offer
                        WHERE provider = :provider AND origin = :origin AND destination = :destination
                          AND departure_date = :date AND fetched_at < :olderThan
                        ORDER BY provider_offer_id""")
                .param("provider", provider.value()).param("origin", route.origin().value())
                .param("destination", route.destination().value()).param("date", route.departureDate())
                .param("olderThan", ts(olderThan))
                .query(KEY).list();
    }

    @Override
    public void upsertAll(Collection<ProviderOffer> offers, Instant fetchedAt) {
        if (offers.isEmpty()) {
            return;
        }
        List<Object[]> rows = new ArrayList<>(offers.size());
        for (ProviderOffer o : offers) {
            var itinerary = o.itinerary();
            OfferGroupKey group = o.groupKey();
            rows.add(new Object[]{
                    o.provider().value(), o.providerOfferId(), group.offerId().value(), group.fingerprint().value(),
                    o.fare().cabin().name(), o.fare().checkedBags(), o.fare().refundable(),
                    itinerary.origin().value(), itinerary.destination().value(), itinerary.departureDate(),
                    ts(itinerary.legs().getFirst().departure().toInstant()), JsonCodec.legs(itinerary),
                    o.basePrice().amount(), o.basePrice().currency().getCurrencyCode(), ts(fetchedAt)});
        }
        template.batchUpdate("""
                INSERT INTO provider_offer (provider, provider_offer_id, group_id, fingerprint, cabin, checked_bags,
                    refundable, origin, destination, departure_date, first_departure, legs, base_amount, base_currency,
                    fetched_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
                ON CONFLICT (provider, provider_offer_id) DO UPDATE SET
                    group_id = EXCLUDED.group_id, fingerprint = EXCLUDED.fingerprint, cabin = EXCLUDED.cabin,
                    checked_bags = EXCLUDED.checked_bags, refundable = EXCLUDED.refundable, origin = EXCLUDED.origin,
                    destination = EXCLUDED.destination, departure_date = EXCLUDED.departure_date,
                    first_departure = EXCLUDED.first_departure, legs = EXCLUDED.legs,
                    base_amount = EXCLUDED.base_amount, base_currency = EXCLUDED.base_currency,
                    fetched_at = EXCLUDED.fetched_at""", rows);
    }

    @Override
    public void deleteByKeys(Collection<ProviderOfferKey> keys) {
        if (keys.isEmpty()) {
            return;
        }
        jdbc.sql("DELETE FROM provider_offer WHERE " + KEYS)
                .param("providers", providers(keys)).param("ids", offerIds(keys)).update();
    }

    @Override
    public List<ProviderOffer> withdrawLocked(ProviderId provider, RouteKey route, Collection<ProviderOfferKey> keys,
                                              Collection<OfferGroupKey> lockedGroups, Instant olderThan) {
        if (keys.isEmpty() || lockedGroups.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("DELETE FROM provider_offer WHERE " + KEYS
                        + " AND provider = :provider AND origin = :origin AND destination = :destination"
                        + " AND departure_date = :date AND group_id = ANY(:groups::uuid[]) AND fetched_at < :olderThan"
                        + " RETURNING " + COLUMNS)
                .param("providers", providers(keys)).param("ids", offerIds(keys))
                .param("provider", provider.value()).param("origin", route.origin().value())
                .param("destination", route.destination().value()).param("date", route.departureDate())
                .param("groups", groupIds(lockedGroups)).param("olderThan", ts(olderThan))
                .query(OFFER).list();
    }

    @Override
    public List<ProviderOfferKey> findStaleKeys(Instant olderThan, int limit) {
        return jdbc.sql("SELECT provider, provider_offer_id FROM provider_offer WHERE fetched_at < :olderThan "
                        + "ORDER BY fetched_at LIMIT :limit")
                .param("olderThan", ts(olderThan)).param("limit", limit).query(KEY).list();
    }

    @Override
    public List<ProviderOffer> expireLocked(Collection<ProviderOfferKey> keys, Collection<OfferGroupKey> lockedGroups,
                                            Instant olderThan) {
        if (keys.isEmpty() || lockedGroups.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("DELETE FROM provider_offer WHERE " + KEYS
                        + " AND group_id = ANY(:groups::uuid[]) AND fetched_at < :olderThan RETURNING " + COLUMNS)
                .param("providers", providers(keys)).param("ids", offerIds(keys))
                .param("groups", groupIds(lockedGroups)).param("olderThan", ts(olderThan))
                .query(OFFER).list();
    }

    @Override
    public List<OfferGroupKey> findDepartedGroupKeys(Instant before, int limit) {
        return jdbc.sql("""
                        SELECT DISTINCT group_id, fingerprint, cabin, checked_bags, refundable FROM provider_offer
                        WHERE first_departure <= :before ORDER BY group_id LIMIT :limit""")
                .param("before", ts(before)).param("limit", limit)
                .query((rs, n) -> new OfferGroupKey(new ItineraryFingerprint(rs.getString("fingerprint")),
                        new FareAttributes(CabinClass.valueOf(rs.getString("cabin")), rs.getInt("checked_bags"),
                                rs.getBoolean("refundable"))))
                .list();
    }

    @Override
    public void deleteGroupsLocked(Collection<OfferGroupKey> lockedGroups) {
        if (lockedGroups.isEmpty()) {
            return;
        }
        jdbc.sql("DELETE FROM provider_offer WHERE group_id = ANY(:groups::uuid[])")
                .param("groups", groupIds(lockedGroups)).update();
    }
}
