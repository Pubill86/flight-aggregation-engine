package com.ota.flights.infrastructure.persistence;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The hot queries use their indexes at volume (ADR-0004 keyset search, ADR-0005 rev 3 re-price paging):
 * 200k offers over 400 routes, then EXPLAIN. A sequential scan here would grow with the whole table.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("Query plans at volume")
class QueryPlanIT {

    private static final JdbcTemplate JDBC = PostgresSupport.template();

    @BeforeAll
    static void seed() {
        PostgresSupport.reset();
        JDBC.execute("""
                INSERT INTO flight_offer (id, origin, destination, departure_date, first_departure, final_amount,
                    final_currency, carriers, rates_version, payload)
                SELECT gen_random_uuid(), 'O' || lpad((i % 20)::text, 2, '0'), 'D' || lpad(((i / 20) % 20)::text, 2, '0'),
                       date '2027-01-01' + (i % 30), timestamptz '2027-01-01 08:00Z' + (i % 30) * interval '1 day',
                       (random() * 1000)::numeric(10, 2), 'EUR', ARRAY['IB'], (i % 3), '{}'::jsonb
                FROM generate_series(1, 200000) AS i""");
        JDBC.execute("ANALYZE flight_offer");
    }

    @Test
    @DisplayName("a keyset search page reads the search index, not the table")
    void searchUsesIndex() {
        List<String> plan = explain("""
                SELECT id, payload FROM flight_offer
                WHERE first_departure > now() - interval '10 years' AND origin = 'O01' AND destination = 'D02'
                  AND departure_date = date '2027-01-05' AND (final_amount, id) > (100, '00000000-0000-0000-0000-000000000000'::uuid)
                ORDER BY final_amount ASC, id ASC LIMIT 21""");

        assertThat(String.join("\n", plan)).contains("flight_offer_search_idx").doesNotContain("Seq Scan");
    }

    @Test
    @DisplayName("a descending page is bounded by the same index")
    void descendingSearch() {
        List<String> plan = explain("""
                SELECT id, payload FROM flight_offer
                WHERE origin = 'O01' AND destination = 'D02' AND departure_date = date '2027-01-05'
                  AND (final_amount, id) < (900, 'ffffffff-ffff-ffff-ffff-ffffffffffff'::uuid)
                ORDER BY final_amount DESC, id DESC LIMIT 21""");

        assertThat(String.join("\n", plan)).contains("flight_offer_search_idx").doesNotContain("Seq Scan");
    }

    @Test
    @DisplayName("re-price paging is an index range scan, not a table scan")
    void repricePagingUsesIndex() {
        List<String> plan = explain("""
                SELECT id FROM flight_offer WHERE rates_version < 2 AND id > '80000000-0000-0000-0000-000000000000'::uuid
                ORDER BY id LIMIT 100""");

        assertThat(String.join("\n", plan)).containsAnyOf("Index Scan", "Index Only Scan").doesNotContain("Seq Scan");
    }

    private static List<String> explain(String sql) {
        List<String> plan = JDBC.queryForList("EXPLAIN " + sql, String.class);
        System.out.println(String.join("\n", plan));
        return plan;
    }
}
