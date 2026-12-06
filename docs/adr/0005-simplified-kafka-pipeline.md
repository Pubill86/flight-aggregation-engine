# ADR-0005: Simplified Kafka pipeline, offer lifecycle and maintenance

- Status: **Accepted** (revision 3, D1 quorum 2026-12-04, quorum log #7–8)
- Deviates from: spec §5 recommended topics, raw-event key and DLQ name (see "Deviations")
- Related: ADR-0002 (identity), ADR-0003 §6 (re-pricing), ADR-0007 (ingestion, locks)

## Context
The spec proposes `flight.raw → flight.normalized → flight.validated →
flight.aggregated` (+ `flight.dlq`). Normalization happens in the provider
adapters (`FlightProviderPort` returns domain `ProviderOffer`s) and validation is a
pure in-memory function, so separate hops only add serialization, latency and
failure modes. Aggregation (cheapest per group) needs *all* stored quotes of a
group, which arrive at different times from different providers; PostgreSQL holds
that state (ADR-0007).

Revision 1 left six issues open; revision 2 resolved them; revision 3 closes the
races found at its D1 review (unscoped set deletes, resurrection of withdrawn
quotes) and specifies DLQ classification, `IN_PROGRESS`, outbox order and
resumable re-pricing.

## Decision

### Topology
```
AggregateFlightsService ─► adapters (normalize) ─► flight.raw  (key: route, OfferBatch v1)
  └► IngestionConsumer ─► IngestFlightsUseCase  (one PostgreSQL transaction:
       snapshot mark, group locks, validate, dedup, select, price, write, outbox)
       └ after commit: Redis guard complete, search-cache eviction
  OutboxRelay (single active) ─► flight.aggregated (key: offerId, OfferChange v1) → SSE (phase 4)
  non-retryable or exhausted ─► flight.raw.dlq (replayable after a fix)
```
| Topic | Key | Partitions | Retention | Payload |
|-------|-----|-----------|-----------|---------|
| `flight.raw` | route `origin-destination-date` | 6 | 7 days | `OfferBatch`, JSON, `schemaVersion: 1` |
| `flight.raw.dlq` | same as source | 6 (= source, so the default partition resolver works) | 14 days | original bytes + headers |
| `flight.aggregated` | `offerId` | 6 | 3 days | `OfferChange`, JSON, `schemaVersion: 1` |

- **Key by route.** One route's batches are applied serially by one consumer,
  which removes most lock contention. It is an optimization only: the per-group
  locks of ADR-0007 remain the correctness mechanism, because quotes can move
  between routes and maintenance tasks write too.
- **Producer**: `acks=all`, `enable.idempotence=true`. Publishing is not atomic
  with the job record; a publish failure marks that provider `FAILED` (ADR-0007).
- **Consumer**: manual acknowledgement after the use case returns
  (at-least-once); duplicates are absorbed by the guard and `processed_event`.
- **`IN_PROGRESS`** (another consumer holds the reservation): `Acknowledgment.nack(1 s)`.
  This re-seeks the record without counting as a failure, so it never consumes the
  retry budget or reaches the DLQ; it ends at the latest when the reservation TTL
  expires (then `ACQUIRED`).
- **Error classification** (`DefaultErrorHandler`):

  | Class | Examples | Handling |
  |-------|----------|----------|
  | Non-retryable | deserialization error, unknown `schemaVersion`, `IllegalArgumentException`/`NullPointerException` from `OfferBatch` invariants | DLQ immediately |
  | Transient infrastructure | `TransientDataAccessException`, `lock_timeout`, deadlock, connection refused, Redis timeout | retry **without limit**, backoff 1 s doubling to 30 s; the partition waits (a database outage must not drain the topic into the DLQ) |
  | Other | unexpected bug | 3 attempts (1 s, 2 s, 4 s), then DLQ |
- **DLQ headers** (spec DLQ section): event id, provider id, correlation id,
  failure reason and exception class, attempt count, original topic/partition/offset,
  timestamp. Implemented as `x-event-id`, `x-provider`, `x-correlation-id`, `x-failure-class`,
  `x-delivery-attempts` (from the error handler's retry listener) and Spring Kafka's `kafka_dlt-*`
  headers; replay strips the failure headers.
- **Size budget** (phase 3): one 16 MiB limit end to end. It is the provider body cap
  (WebClient), the producer `max.request.size` (zstd-compressed) and `max.message.bytes` on
  `flight.raw` and its DLQ. A larger batch fails to publish, and the job marks that provider
  FAILED; it is never lost silently. Topics created before phase 3 need the same
  `max.message.bytes` set by hand.
- **Replay**: an admin operation re-publishes a DLQ record to `flight.raw`
  unchanged (same event id). Non-retryable records fail again by construction:
  they are replayed only after a code fix, or discarded. Replays cannot resurrect
  data thanks to the snapshot high-water mark (1) and the version guard (5).
- **Outbox**: `OfferChangeNotifier` inserts `outbox_event` rows in the ingestion
  transaction. One relay instance is active at a time (PostgreSQL advisory lock);
  it reads unsent rows `ORDER BY id` (batch 500, every 500 ms), publishes, and marks
  them sent, so changes to one offer are published in commit order. Sent rows are
  purged after 1 day. Each change carries its id for consumer de-duplication.
- **Kafka-less profile** (`pipeline=in-process`, local runs and fast tests):
  `RawOfferPublisher` calls `IngestFlightsUseCase` directly, and the relay drains the
  outbox to an in-process sink (the SSE broadcaster in phase 4) instead of Kafka.
- Kafka transactions are not used: they cannot make Kafka, PostgreSQL and Redis
  atomic (spec §5); the outbox plus idempotent consumers can.

### Write invariant (all write paths)
> A `provider_offer` row is inserted, updated, moved or deleted only by a
> transaction that holds the lock of the group the row is in (before and after
> the change).

Every writer therefore follows **candidates → lock → re-read under lock → write
by key and predicate → re-aggregate the groups of the rows actually written**:
1. Compute candidate keys (batch keys, withdrawal or expiry candidates).
2. Lock the candidates' groups (stored and new), re-read the candidates' current
   groups under lock, lock any new ones, and repeat until stable (ADR-0007 loop,
   extended to withdrawal and expiry candidates).
3. Delete or update **by key, the writer's full predicate and locked group**, e.g.
   withdrawal: `DELETE … WHERE key IN (:candidates) AND provider = :p AND route = :r
   AND group_key IN (:locked) AND fetched_at < :t RETURNING …`; expiry: the same
   without provider/route, with `fetched_at < now − max-age`. Because a row in a
   locked group cannot change under us, the predicate is evaluated on stable data.
   A candidate that has meanwhile left the writer's scope (e.g. moved to another
   route by a newer batch) no longer matches and is not touched.
4. Re-aggregate exactly the groups returned by step 3 plus the batch's groups.
5. After commit, evict the search-cache routes of every changed offer (ingestion
   and maintenance alike).

The departed purge follows the same steps: it locks each page's groups before
deleting them.

### Resolution of the open issues
1. **Withdrawn offers – snapshot supersede with a high-water mark.**
   - An `OfferBatch` is one provider's **complete** answer for one route
     (`OfferBatch.route`); every offer in it must be on that route (adapters count
     off-route offers as malformed). Successful empty answers are published too.
   - First statement of the ingestion transaction: advance the snapshot mark
     `provider_route_snapshot(provider, route) := batch.fetchedAt` **unless older**
     (`INSERT … ON CONFLICT DO UPDATE … WHERE excluded.fetched_at >= fetched_at RETURNING`).
     No row returned → the batch is older than a snapshot already applied: it is
     recorded as processed and returns `STALE` with no other write. Equal timestamps
     are both applied (distinct event ids; per-quote last-write-wins). The row lock
     also serializes same-route batches. `fetchedAt` comes from the aggregating
     instance's clock, so instances must be NTP-synchronized; a skewed batch is at
     worst dropped and repaired by the next fetch.
   - A batch whose `fetchedAt` is older than `now − quote-max-age` is `STALE` too.
   - Withdrawal: stored quotes of that provider on that route, absent from the
     batch and with `fetched_at < batch.fetchedAt`, are deleted following the write
     invariant. Malformed offers are therefore withdrawn as well: conservative,
     because an unparseable quote must not keep selling an older price.
   - Withdrawn quotes cannot be resurrected: an older replay is rejected by the
     mark; a newer batch that still contains the quote is, by definition, current.
2. **Expiry and departed offers.**
   - Expiry: maintenance deletes quotes with `fetched_at < now − quote-max-age`
     (default 6 h) under the write invariant and re-aggregates their groups. A
     provider that keeps failing therefore stops influencing prices after 6 h.
   - Departed: search excludes `first_departure <= now` (ADR-0007). Maintenance
     deletes departed groups (`flight_offer` and their `provider_offer` rows) in
     pages, without change events. `OfferChange` v1 carries `firstDepartureAt`,
     and its contract states that consumers expire offers at that time themselves.
3. **Re-pricing – resumable and monotonic.** `rates.version` is a positive
   integer, increased with every rates change. It travels with the rates snapshot
   that priced a run (`RatesSnapshot.version`, ADR-0003 §7), never read separately
   from configuration. `flight_offer.rates_version` records the version each row
   was priced with and is written on **every** upsert, including groups that hold
   only selling-currency quotes. The re-price task also stamps every group it
   re-aggregates, even when nothing material changed (version-only update, no
   change event), so a page it has processed never matches again. The highest
   version ever seen is stored; an instance configured with a lower version logs a
   warning and does not re-price. The periodic task (every 5 min, and at startup)
   pages through `rates_version < current` with a keyset cursor on `offer_id`
   (walks the primary key in order and filters on `rates_version`, so each page
   costs O(page + skipped rows); verified with `EXPLAIN` in phase 3), so the task
   always progresses; a crash
   resumes at the next run, and rows written by old instances during a rolling
   deploy are picked up later.
4. **Departure-date correctness.** Resolved by contract: providers send local
   offsets (`docs/providers/README.md`); an adapter receiving a timestamp without
   an offset counts the offer as malformed. The route date is the local date of
   the first departure (ADR-0002).
5. **Version guard per quote.** `provider_offer.fetched_at` is the `fetchedAt` of
   the batch that wrote it. Under the group locks, batch quotes whose stored quote is
   newer are dropped **before** aggregation, upsert and delete (valid or rejected),
   so an older quote never wins in memory, overwrites, or deletes a newer one. This
   covers quotes that moved between routes, which the per-route mark cannot see.
   Dropped quotes are counted in the ingest result. Equal timestamps are harmless
   (event-id de-duplication).
6. **Stuck jobs.** Job state changes are compare-and-set on the status:
   `AggregationJobRepository.saveIfUnfinished` succeeds only while the stored job is
   `PENDING`/`RUNNING`. A sweeper fails jobs that are still unfinished after
   the longest possible queue wait plus their own run plus 60 s ("abandoned"; 228 s
   with 8 threads, a queue of 100 and the 12 s deadline). An executor whose RUNNING
   write is refused stops without calling providers. Whichever of the sweeper or the executor writes
   first wins, and the other's write is ignored.

### Retention
| Table | Kept | Purged by |
|-------|------|-----------|
| `provider_route_snapshot` | until the route date is more than 1 day in the past (then no batch for it can be fresh) | `purgeDeparted` |
| `processed_event` | 15 days, longer than the `flight.raw` (7 d) and DLQ (14 d) retention; any later replay is older than `quote-max-age`, so it is `STALE` anyway | `purgeHousekeeping` |
| `outbox_event` (sent) | 1 day | infrastructure `MaintenanceRunner` (`OutboxRelay.purgeSent`): the outbox is the adapter's own table, so it has no application port |
| finished `aggregation_job` | 7 days | `purgeHousekeeping` |

Replay runbook note: a DLQ record older than `quote-max-age` (6 h) is always
`STALE` by design; replay it only to confirm it is harmless.

### Maintenance
`MaintenanceUseCase` (application layer): `expireStaleQuotes`, `purgeDeparted`,
`repriceOutdatedGroups`, `failAbandonedJobs`, `purgeHousekeeping`. The infrastructure schedules each
under a PostgreSQL advisory lock (one active instance). Every run gets a causation
id for its `OfferChange`s. Work is paged at 100 groups per transaction, keeping
lock hold times well below ingestion's 5 s `lock_timeout`.

## Port changes (phase 3)
- `OfferBatch.route` (`RouteKey`), with every offer on that route; `IngestResult`
  gains `STALE` and a `staleQuotes` count.
- `ProviderSnapshotRepository`: `advance(provider, route, fetchedAt) : boolean`,
  `deleteRoutesBefore(date, limit)`.
- `ProcessedEventRepository.deleteRecordedBefore(instant, limit)`; outbox and job
  equivalents for housekeeping.
- `ProviderOfferRepository`:
  - `upsertAll(offers, fetchedAt)`;
  - `fetchedAtOf(keys) : Map<ProviderOfferKey, Instant>`;
  - `findKeysByProviderAndRoute(provider, route, olderThan)`;
  - `findStaleKeys(olderThan, limit)`;
  - `withdrawLocked(provider, route, keys, lockedGroups, olderThan) : List<ProviderOffer>`
    and `expireLocked(keys, lockedGroups, olderThan) : List<ProviderOffer>`, each
    deleting with its full predicate and returning the rows actually deleted;
  - `findDepartedGroupKeys(before, limit)`, then `deleteGroupsLocked(groups)`.
- `FlightOfferRepository`:
  - `upsertAll(offers, ratesVersion)`;
  - `stampRatesVersion(ids, version)`;
  - `findIdsToReprice(belowVersion, afterId, limit)`, keyset;
  - `deleteByIds`, already present.
- `RatesSnapshot.version` (domain).
- `AggregationJobRepository`: `saveIfUnfinished` (compare-and-set on PENDING/RUNNING),
  `findUnfinishedCreatedBefore`, `deleteFinishedBefore`.
- `RatesVersionStore` (highest version seen).
- `MaintenanceUseCase`.
- `OfferChange.firstDepartureAt`.

## Deviations from the spec
- Two processing hops instead of four (rationale above).
- Raw events keyed by route, not provider or batch: same-route serialization.
- DLQ named `flight.raw.dlq` (per source topic) instead of `flight.dlq`, so the
  DLQ mirrors its source's partitioning and replay target.

## Consequences
- One place, the ingestion transaction, decides what the read model contains.
- Withdrawn and expired quotes disappear and cannot be resurrected. Stale prices
  are bounded at 6 h.
- Unlimited transient retries can stall a partition while the cause persists:
  phase 5 must alert on consumer lag per partition and on delivery-attempt counts.
  The implementation must verify that long backoffs do not exceed
  `max.poll.interval.ms` (Spring Kafka pauses the container for back-off).
- A relay that takes over the outbox lock may re-publish a few rows: consumers
  de-duplicate by change id.
- Open risk (phase 5): a broken provider answering HTTP 200 with an empty list
  would withdraw its quotes for that route. Mitigation candidate: anomaly check
  (e.g. an empty answer on a route that previously had more than N offers is
  treated as a failure) behind the circuit breaker.

## Sizing
1M combinations/day ≈ 12 msg/s average. Designing for a burst of the whole day in
10 minutes (~1.7k msg/s): 6 partitions, 3 consumers, batch upserts of 500 rows fit
comfortably in one PostgreSQL instance. Hot routes concentrate on one partition,
which is acceptable at this load.
