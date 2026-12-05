-- Seeds :rows synthetic aggregated offers into flight_offer for the k6 search scenarios (perf/README.md).
--   docker compose exec -T postgres psql -U flights -d flights -v rows=1000000 < perf/seed/seed-offers.sql
-- 5 % of the rows go to the hot route MAD-JFK on 2027-01-15 (deep pagination); the rest spread over 380 routes
-- and 60 dates. Rows are marked with provider "perf-seed"; re-running replaces them. Payloads decode like real
-- offers: the id is derived from the itinerary fingerprint and fare as in OfferGroupKey.offerId() (ADR-0002), and
-- the prices equal the indexed columns, so cursors page correctly.
\set ON_ERROR_STOP on
\timing on

DELETE FROM flight_offer WHERE payload #>> '{selected,provider}' = 'perf-seed';

WITH airports AS (
    SELECT array['MAD','BCN','JFK','LHR','CDG','FCO','AMS','FRA','LIS','MUC',
                 'ZRH','DUB','ATH','VIE','CPH','OSL','ARN','BRU','MIA','BOS'] AS codes
), carriers AS (
    SELECT array['IB','VY','BA','AF','KL','LH','TP','AZ','UX','DL'] AS codes
), rows AS (
    SELECT i,
           (i % 20 = 0) AS hot,
           1 + (hashint4(i) & 2147483647) % 20 AS o,
           1 + (hashint4(i + 7) & 2147483647) % 19 AS d_offset,
           (hashint4(i + 13) & 2147483647) % 60 AS day,
           1 + (hashint4(i + 29) & 2147483647) % 10 AS c,
           (hashint4(i + 31) & 2147483647) % 1080 AS minute,
           round((40 + ((hashint4(i + 37) & 2147483647) % 196000) / 100.0)::numeric, 2) AS final_amount
    FROM generate_series(1, :rows) AS i
), shaped AS (
    SELECT r.i, r.final_amount,
           CASE WHEN r.hot THEN 'MAD' ELSE a.codes[r.o] END AS origin,
           CASE WHEN r.hot THEN 'JFK' ELSE a.codes[1 + (r.o - 1 + r.d_offset) % 20] END AS destination,
           CASE WHEN r.hot THEN date '2027-01-15' ELSE date '2027-01-01' + r.day END AS departure_date,
           c.codes[r.c] AS carrier, r.minute
    FROM rows r, airports a, carriers c
), priced AS (
    SELECT s.*,
           (s.departure_date + time '05:00' + s.minute * interval '1 minute') AS departure_local,
           round(s.final_amount / 1.05, 2) AS base_amount,
           (100 + s.i % 8900)::text AS flight_number
    FROM shaped s
), keyed AS (
    -- fingerprint = sha256("v1|carrier|number|origin|destination|UTC instant"), group = fingerprint + "|ECONOMY|1|N"
    SELECT p.*, sha256(convert_to(encode(sha256(convert_to(
               'v1|' || p.carrier || '|' || p.flight_number || '|' || p.origin || '|' || p.destination || '|'
               || to_char(p.departure_local, 'YYYY-MM-DD"T"HH24:MI:SS"Z"'), 'UTF8')), 'hex')
               || '|ECONOMY|1|N', 'UTF8')) AS h
    FROM priced p
)
INSERT INTO flight_offer (id, origin, destination, departure_date, first_departure, final_amount, final_currency,
                          carriers, rates_version, payload)
-- id = first 128 bits of the group hash as an RFC 9562 version-8 UUID
SELECT encode(set_byte(set_byte(substring(p.h FROM 1 FOR 16), 6, (get_byte(p.h, 6) & 15) | 128),
                       8, (get_byte(p.h, 8) & 63) | 128), 'hex')::uuid, p.origin, p.destination, p.departure_date,
       (p.departure_local AT TIME ZONE 'UTC'), p.final_amount, 'EUR', array[p.carrier], r.version,
       jsonb_build_object(
           'offerCount', 1,
           'basePrice', jsonb_build_object('amount', p.base_amount::text, 'currency', 'EUR'),
           'markup', jsonb_build_object('amount', (p.final_amount - p.base_amount)::text, 'currency', 'EUR'),
           'finalPrice', jsonb_build_object('amount', p.final_amount::text, 'currency', 'EUR'),
           'selected', jsonb_build_object(
               'provider', 'perf-seed', 'providerOfferId', 'SEED-' || p.i, 'cabin', 'ECONOMY',
               'checkedBags', 1, 'refundable', false,
               'basePrice', jsonb_build_object('amount', p.base_amount::text, 'currency', 'EUR'),
               'legs', jsonb_build_array(jsonb_build_object(
                   'carrier', p.carrier, 'flightNumber', p.flight_number,
                   'origin', p.origin, 'destination', p.destination,
                   'departure', to_char(p.departure_local, 'YYYY-MM-DD"T"HH24:MI') || 'Z',
                   'arrival', to_char(p.departure_local + interval '2 hours 30 minutes', 'YYYY-MM-DD"T"HH24:MI') || 'Z'))))
FROM keyed p
-- the current rates version: maintenance reprices (and, with no provider quotes, deletes) rows below it
CROSS JOIN (SELECT COALESCE(max(version), 1) AS version FROM rates_version) r
ON CONFLICT (id) DO NOTHING;

ANALYZE flight_offer;
SELECT count(*) AS seeded, count(*) FILTER (WHERE origin = 'MAD' AND destination = 'JFK'
       AND departure_date = '2027-01-15') AS hot_route
FROM flight_offer WHERE payload #>> '{selected,provider}' = 'perf-seed';
