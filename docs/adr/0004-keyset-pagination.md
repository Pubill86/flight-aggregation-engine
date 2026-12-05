# ADR-0004: Keyset (cursor) pagination for flight search

- Status: Accepted (domain contract in phase 1, codec in phase 2, SQL in phase 3)

## Context
Search over up to ~1M priced offers per day, sorted by price, with filters on
origin, destination, departure date, max price and carrier. Users and the
dashboard page through results; some clients page deeply.

## Decision
Keyset pagination ordered by `(final_price, itinerary_offer_id)`:

```sql
WHERE origin = :o AND destination = :d AND departure_date = :date
  AND final_price <= :max AND (:carrier IS NULL OR carriers @> ARRAY[:carrier])
  AND (final_price, id) > (:lastPrice, :lastId)
ORDER BY final_price, id
LIMIT :pageSize + 1          -- +1 to know if there is a next page
```

backed by a composite index `(origin, destination, departure_date, final_price, id)`.

For `PRICE_DESC` both keys reverse: `AND (final_price, id) < (:lastPrice, :lastId)
ORDER BY final_price DESC, id DESC`.

**Identifier:** the row is an aggregated *offer* (one itinerary can have several
fares, ADR-0002), so the tie-breaker and the spec's `GET /api/v1/flights/{id}`
use the deterministic `FlightOfferId` (UUID), not an itinerary id. Java orders
`FlightOfferId` by its lower-case string, which equals PostgreSQL's byte order for
`uuid`. `FlightOfferRepositoryContract`, run against PostgreSQL by `PostgresAdaptersContractIT`,
walks every keyset page and asserts the SQL order equals `SortOrder.comparator()`.

The cursor is opaque to clients: Base64URL of `(sort, lastPrice, lastId,
filterHash)` with an HMAC signature. The server rejects a cursor whose signature
is invalid or whose `filterHash` does not match the current filters (HTTP 400).

## Why not offset
| | Offset `LIMIT n OFFSET k` | Keyset |
|---|---|---|
| Cost of page *p* | O(k + n): the DB reads and discards *k* rows | O(log N + n): index seek |
| Deep pages (k = 100 000) | seconds, grows linearly | same as page 1 |
| Concurrent inserts/price changes | rows shift → duplicates and skips | stable relative to the last seen key |
| Random "jump to page 57" | yes | no (not needed for this UX: "load more") |
| Cacheable pages | key changes when data shifts | cursor is a stable cache-key component |

## Price changes between pages
An offer whose price changes after the user saw page 1 may move past or behind
the cursor: it can be skipped or seen twice. This is accepted ("snapshot-free"
semantics, like most OTA result lists); the deterministic tie-breaker guarantees
no row is lost among equal prices, and the frontend de-duplicates by id.
