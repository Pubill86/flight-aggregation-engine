# Data modeling and pagination up to 1,000,000 rows

Why the data is modeled the way it is, and why search pages stay fast with
1,000,000 offers. The binding decisions are in
[ADR-0002](../docs/adr/0002-itinerary-identity-and-deduplication.md),
[ADR-0003](../docs/adr/0003-money-currency-and-pricing.md) and
[ADR-0004](../docs/adr/0004-keyset-pagination.md). The schema is in
[`V1__read_model.sql`](../infrastructure/src/main/resources/db/migration/V1__read_model.sql). Every table,
Kafka topic and Redis key, with diagrams and the API contracts, is described in
[data-model.md](../docs/architecture/data-model.md).

## Domain model

| Type | Kind | Why |
|------|------|-----|
| `AirportCode`, `AirlineCode`, `FlightNumber`, `ProviderId` | Value objects (records) | They validate in the constructor, so a malformed code cannot exist. A provider record that fails here counts as malformed, not as an error. |
| `Money` | Value object over `BigDecimal` + `Currency` | Exact decimal arithmetic. It refuses to mix currencies. |
| `FlightLeg`, `Itinerary` | Value objects | Leg times stay `OffsetDateTime` as the provider sent them. The fingerprint uses UTC instants, so offsets and padding differences between providers do not split one journey into two. |
| `ItineraryFingerprint` | SHA-256 of `v1\|carrier\|number\|origin\|destination\|<UTC departure>;…` | It identifies the journey regardless of provider and price. The version prefix allows a future change of the canonical form. Arrival time is excluded because providers disagree on it. |
| `OfferGroupKey` | Fingerprint + `FareAttributes` (cabin, bags, refundable) | The unit of deduplication: an Economy and a Business fare on the same flights stay separate. |
| `FlightOfferId` | UUID derived from `OfferGroupKey` | The same group always gets the same id. Upserts, replays and cursors therefore stay stable. |
| `FlightOffer` | Aggregate (selected offer, base, markup, final, offer count) | Only `PricingService` creates it. The constructor checks that base + markup = final, which keeps the markup applied exactly once. |

## Storage model

Two tables hold the offers. There is no itinerary table, because a journey has
no life of its own outside its offers.

| Table | One row per | Key | Role |
|-------|-------------|-----|------|
| `provider_offer` | Provider quote | `(provider, provider_offer_id)` | Write model. All live quotes of each group, so the cheapest offer can be recomputed from PostgreSQL when any quote changes. |
| `flight_offer` | Offer group | `id` = `FlightOfferId` | Read model. One priced, cheapest offer per group; search reads only this table. |

Modeling choices for `flight_offer`:

- **Denormalized search columns.** `origin`, `destination`, `departure_date`,
  `first_departure`, `final_amount`, `final_currency` and `carriers` are copied out
  of the aggregate, so filters and ordering use plain indexed columns.
- **The aggregate is stored as `jsonb`.** Search never filters on its contents.
  One read rebuilds the whole `FlightOffer`, with no joins to legs or quotes.
- **Money as unconstrained `numeric`.** Amounts keep their `BigDecimal` scale
  through a round trip. All amounts are in one selling currency, so price order and
  the `maxPrice` filter are meaningful (ADR-0003).
- **`carriers text[]` with a GIN index.** The carrier filter matches any leg's
  carrier with `@>`.
- **`departure_date` is the local date at the origin.** That is the date a
  traveler searches for; an instant has no date.

Volume: 1,000,000 combinations a day is about 12 messages/s on average. The
ingestion is sized for a burst of a whole day in 10 minutes (about 1.7k/s): 6
partitions, 3 consumers and batch upserts in a single PostgreSQL
([ADR-0005, Sizing](../docs/adr/0005-simplified-kafka-pipeline.md#sizing)). Kafka
keys batches by route, so batches for one route are applied one at a time, which
avoids most lock contention.

## Pagination

### Keyset, not offset

```sql
SELECT id, payload FROM flight_offer
WHERE first_departure > :now
  AND origin = :o AND destination = :d AND departure_date = :date    -- each filter optional
  AND final_currency = :cur AND final_amount <= :maxPrice
  AND carriers @> ARRAY[:carrier]::text[]
  AND (final_amount, id) > (:lastPrice, :lastId)                     -- < for descending order
ORDER BY final_amount, id                                            -- DESC, DESC for descending order
LIMIT :pageSize + 1                                                  -- one extra row shows whether a next page exists
```

Index: `flight_offer_search_idx (origin, destination, departure_date, final_amount, id)`.

| | `OFFSET k` | Keyset |
|---|---|---|
| Page cost at 1M rows | O(k + n): page 5,000 of 20 reads 100,000 rows and throws them away | O(log N + n): an index seek, then `n` rows, at any depth |
| Concurrent writes | Rows shift, so pages skip or repeat rows | Stable relative to the last key seen |
| Cacheability | The key changes when data shifts | The cursor is a stable part of the cache key |
| Jump to page *p* | Possible | Not possible. The dashboard uses "load more", which does not need it. |

The API exposes this as `GET /api/v1/flights/search`: the response carries
`nextCursor` (null on the last page) and `hasNext`, and the client sends the cursor
back unchanged ([ADR-0008](../docs/adr/0008-rest-api-and-sse.md)).

### Why it holds at 1,000,000 rows

- **Constant page cost.** The route and date equality prefix narrows the index to
  one route-day. The `(final_amount, id)` suffix already gives the sort order, so
  PostgreSQL reads `pageSize + 1` index entries and stops. There is no sort step
  and no count.
- **Bounded page size.** `pageSize` is between 1 and 100 (default 20), enforced by
  `SearchCriteria`. No request can ask for an unbounded result.
- **Deterministic order.** `id` is the tie-breaker, so among equal prices no row
  is lost or repeated between pages. Java's order of `FlightOfferId` matches
  PostgreSQL's `uuid` order, and a contract test checks it.
- **Tamper-proof cursor.** The cursor is
  `base64url(v1|sort|lastPrice|lastId|filterHash).HMAC-SHA256` (`CursorCodec`).
  Clients cannot forge a position, and a cursor reused with other filters is
  rejected.
- **Cache.** Pages are cached in Redis for 60 s. Ingestion evicts a route's pages
  with one `INCR` of that route's generation counter, so eviction cost does not
  depend on the size of the keyspace (ADR-0007).
- **The table stays small.** Departed offers are excluded at query time
  (`first_departure > now`) and purged by maintenance. Quotes not confirmed for
  6 h expire. The table holds the live inventory, not the history.

### Evidence

| Test | What it proves |
|------|----------------|
| `QueryPlanIT` | With 200,000 offers over 400 routes, ascending and descending keyset pages run as an index scan on `flight_offer_search_idx`; `EXPLAIN` shows no sequential scan. |
| `FlightOfferRepositoryContract` (in-memory and PostgreSQL) | Walking every page returns each offer exactly once, in comparator order with the id tie-break. Filters are covered too. |
| `SearchFlightsServiceTest`, `CursorCodec` tests | Page size, next-cursor detection, and rejection of forged or reused cursors. `maxPrice` is bounded (at most 1,000,000,000 and 2 decimals), so it cannot inflate the filter hash or overflow PostgreSQL `numeric`. |
| k6 `search.js` on 1,000,000 seeded offers ([perf/README.md](../perf/README.md)) | At 160 searches/s on one instance with a warm database: cold search p95 53 ms, cached 7 ms. Walking all 500 pages of a 50,000-offer route: page p95 30 ms, last 10 pages p95 16 ms, so page cost does not grow with depth. |

### Accepted semantics

An offer whose price changes between two page requests can be skipped or seen
twice (pages are not taken from one snapshot). This is common in OTA result lists.
The deterministic tie-breaker still guarantees that no row is lost among equal
prices, and clients can de-duplicate by id. The
[limitations](limitations-and-trade-offs.md) cover searches without a full route
and the conditions of the 1M-row measurement.
