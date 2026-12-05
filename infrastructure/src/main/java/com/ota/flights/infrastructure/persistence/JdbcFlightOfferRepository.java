package com.ota.flights.infrastructure.persistence;

import com.ota.flights.infrastructure.json.JsonCodec;
import com.ota.flights.application.port.out.FlightOfferRepository;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.FlightOfferId;
import com.ota.flights.domain.search.SearchCriteria;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static com.ota.flights.infrastructure.persistence.Sql.ts;

/**
 * PostgreSQL read model of aggregated offers. Search is keyset-paged on {@code (final_amount, id)} in the
 * direction of the sort (ADR-0004); uuid ordering equals {@link FlightOfferId}'s lexical ordering.
 */
public class JdbcFlightOfferRepository implements FlightOfferRepository {

    private static final RowMapper<FlightOffer> OFFER = (rs, n) ->
            JsonCodec.flightOffer(rs.getObject("id", UUID.class), rs.getString("payload"));

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final Timer searchTimer;
    private final Timer findTimer;

    public JdbcFlightOfferRepository(JdbcClient jdbc, JdbcTemplate template) {
        this(jdbc, template, new SimpleMeterRegistry());
    }

    /** @param registry receives {@code flights.db.queries}, the latency of the search and lookup queries */
    public JdbcFlightOfferRepository(JdbcClient jdbc, JdbcTemplate template, MeterRegistry registry) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.template = Objects.requireNonNull(template, "template");
        this.searchTimer = queryTimer(registry, "search");
        this.findTimer = queryTimer(registry, "find_by_id");
    }

    private static Timer queryTimer(MeterRegistry registry, String query) {
        return Timer.builder("flights.db.queries").description("Read-model query latency").tag("query", query)
                .publishPercentileHistogram().register(registry);
    }

    @Override
    public List<FlightOffer> search(SearchCriteria criteria, Instant departingAfter, int limit) {
        StringBuilder sql = new StringBuilder("SELECT id, payload FROM flight_offer WHERE first_departure > :after");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("after", ts(departingAfter));
        if (criteria.origin() != null) {
            sql.append(" AND origin = :origin");
            params.put("origin", criteria.origin().value());
        }
        if (criteria.destination() != null) {
            sql.append(" AND destination = :destination");
            params.put("destination", criteria.destination().value());
        }
        if (criteria.departureDate() != null) {
            sql.append(" AND departure_date = :date");
            params.put("date", criteria.departureDate());
        }
        if (criteria.maxPrice() != null) {
            sql.append(" AND final_currency = :currency AND final_amount <= :maxPrice");
            params.put("currency", criteria.maxPrice().currency().getCurrencyCode());
            params.put("maxPrice", criteria.maxPrice().amount());
        }
        if (criteria.carrier() != null) {
            sql.append(" AND carriers @> ARRAY[:carrier]::text[]");
            params.put("carrier", criteria.carrier().value());
        }
        boolean ascending = criteria.sort().ascending();
        if (criteria.cursor() != null) {
            sql.append(ascending ? " AND (final_amount, id) > (:lastPrice, :lastId::uuid)"
                    : " AND (final_amount, id) < (:lastPrice, :lastId::uuid)");
            params.put("lastPrice", criteria.cursor().lastPrice());
            params.put("lastId", criteria.cursor().lastId().toString());
        }
        String direction = ascending ? "ASC" : "DESC";
        sql.append(" ORDER BY final_amount ").append(direction).append(", id ").append(direction).append(" LIMIT :limit");
        params.put("limit", limit);
        return searchTimer.record(() -> jdbc.sql(sql.toString()).params(params).query(OFFER).list());
    }

    @Override
    public Optional<FlightOffer> findById(FlightOfferId id) {
        return findTimer.record(() -> jdbc.sql("SELECT id, payload FROM flight_offer WHERE id = :id")
                .param("id", id.value()).query(OFFER).optional());
    }

    @Override
    public List<FlightOffer> findByIds(Collection<FlightOfferId> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT id, payload FROM flight_offer WHERE id = ANY(:ids::uuid[]) ORDER BY id")
                .param("ids", text(ids)).query(OFFER).list();
    }

    @Override
    public void upsertAll(Collection<FlightOffer> offers, long ratesVersion) {
        if (offers.isEmpty()) {
            return;
        }
        List<Object[]> rows = new ArrayList<>(offers.size());
        for (FlightOffer o : offers) {
            var itinerary = o.itinerary();
            rows.add(new Object[]{
                    o.id().value(), itinerary.origin().value(), itinerary.destination().value(), itinerary.departureDate(),
                    ts(itinerary.legs().getFirst().departure().toInstant()), o.finalPrice().amount(),
                    o.finalPrice().currency().getCurrencyCode(),
                    itinerary.carriers().stream().map(c -> c.value()).toArray(String[]::new),
                    ratesVersion, JsonCodec.flightOffer(o)});
        }
        template.batchUpdate("""
                INSERT INTO flight_offer (id, origin, destination, departure_date, first_departure, final_amount,
                    final_currency, carriers, rates_version, payload, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, now())
                ON CONFLICT (id) DO UPDATE SET
                    origin = EXCLUDED.origin, destination = EXCLUDED.destination,
                    departure_date = EXCLUDED.departure_date, first_departure = EXCLUDED.first_departure,
                    final_amount = EXCLUDED.final_amount, final_currency = EXCLUDED.final_currency,
                    carriers = EXCLUDED.carriers, rates_version = EXCLUDED.rates_version,
                    payload = EXCLUDED.payload, updated_at = now()""", rows);
    }

    @Override
    public void deleteByIds(Collection<FlightOfferId> ids) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.sql("DELETE FROM flight_offer WHERE id = ANY(:ids::uuid[])").param("ids", text(ids)).update();
    }

    @Override
    public void stampRatesVersion(Collection<FlightOfferId> ids, long ratesVersion) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.sql("UPDATE flight_offer SET rates_version = :version WHERE id = ANY(:ids::uuid[])")
                .param("version", ratesVersion).param("ids", text(ids)).update();
    }

    @Override
    public List<FlightOfferId> findIdsToReprice(long belowVersion, FlightOfferId afterId, int limit) {
        var statement = afterId == null
                ? jdbc.sql("SELECT id FROM flight_offer WHERE rates_version < :version ORDER BY id LIMIT :limit")
                : jdbc.sql("SELECT id FROM flight_offer WHERE rates_version < :version AND id > :after::uuid "
                        + "ORDER BY id LIMIT :limit").param("after", afterId.toString());
        return statement.param("version", belowVersion).param("limit", limit)
                .query((rs, n) -> new FlightOfferId(rs.getObject("id", UUID.class))).list();
    }

    private static String[] text(Collection<FlightOfferId> ids) {
        return ids.stream().map(FlightOfferId::toString).distinct().toArray(String[]::new);
    }
}
