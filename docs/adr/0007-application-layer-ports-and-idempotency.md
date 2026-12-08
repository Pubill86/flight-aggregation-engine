# ADR-0007: Application layer – use cases, ports, cursor codec and idempotent ingestion

- Status: Accepted (phase 2)
- Refines: spec §4 (Application Layer), §5–6 (idempotency), §10 (cursor), ADR-0004, ADR-0005

## Context
The application layer orchestrates the domain against infrastructure it must not
know. It has to (a) fan out to three unreliable providers with an overall deadline
and partial results, (b) ingest offers idempotently under at-least-once delivery,
and (c) serve keyset-paginated, cached searches with tamper-proof cursors.

## Decision

### Module
`application` depends on `domain` only (no Spring). Concurrency uses JDK
`CompletableFuture`/`Executor` (the brief's "Reactor for provider calls" stays
inside the WebClient adapters, which return `CompletableFuture`s – one concurrency
model per layer).

### Input ports (use cases)
| Port | Responsibility |
|------|----------------|
| `SearchFlightsUseCase` | validate query → criteria, decode cursor, cache-aside search, encode next cursor |
| `GetFlightOfferUseCase` | fetch one aggregated offer by `FlightOfferId` |
| `AggregateFlightsUseCase` | create an `AggregationJob`, fan out to all providers asynchronously, publish raw offer batches, track per-provider outcome |
| `IngestFlightsUseCase` | idempotently merge a batch with stored offers, re-aggregate affected groups, persist, notify |

### Output ports
`FlightProviderPort` (one per provider), `RawOfferPublisher`,
`ProviderOfferRepository`, `FlightOfferRepository`, `AggregationJobRepository`,
`ProcessedEventRepository`, `IdempotencyGuard`, `UnitOfWork`, `SearchCachePort`,
`OfferChangeNotifier` (outbox/SSE), plus the domain's `ExchangeRates`.

### Provider fan-out
All providers are called concurrently; the application waits until every call has
finished **or the overall deadline (default 12 s) expires**. Each provider gets an
outcome `SUCCEEDED | FAILED | TIMED_OUT` with offer count and latency. Job status:
`COMPLETED` (all succeeded), `PARTIAL` (≥ 1 succeeded), `FAILED` (none). Per-call
timeout/retry/circuit-breaker are the adapter's job (Resilience4j); the deadline is
the application's guarantee that one slow provider never holds a job (and its
executor thread) indefinitely.

**Time budget** (amended at the phase-2 gate). Aggregation is an asynchronous job,
so the deadline does not block a user request; it must instead let a slow but
healthy provider (latency up to 5000 ms) answer, and leave room for one retry:
`perAttemptTimeout × maxAttempts + backoff ≤ deadline`, i.e. by default
5.5 s × 2 + 0.5 s = 11.5 s ≤ 12 s. Adapters must propagate cancellation of the
returned future to the HTTP request (`FlightProviderPort` contract), so timed-out
calls release their connection.

### Idempotent ingestion (two-layer guard)
1. `IdempotencyGuard.tryAcquire(eventId, ttl)` (Redis `SET NX PX`, fast path):
   `ALREADY_COMPLETED` → `DUPLICATE`; `IN_PROGRESS` → `IN_PROGRESS` (the consumer
   retries later; nothing is acknowledged); `ACQUIRED` → continue.
2. `ProcessedEventRepository.exists(eventId)` (durable truth, PostgreSQL) → if
   present, `complete` the reservation and return `DUPLICATE`. This covers Redis
   having lost its keys.
3. Inside `UnitOfWork`: load stored offers of the affected groups, append the batch
   (last quote wins, ADR-0002 §4), run `FlightAggregationService`, upsert provider
   offers and flight offers, delete groups left without a valid offer, record the
   event as processed, write change notifications (outbox). Only offers that
   *materially* changed (final/base price, winner, competitor count) are written
   and notified, so identical re-quotes cause no writes and no cache churn.
4. After commit: `IdempotencyGuard.complete(eventId)`, evict affected cache routes.
5. On any failure: `IdempotencyGuard.release(eventId)` and rethrow – the reservation
   never outlives a failed transaction, so a retry can proceed immediately.

Correctness never depends on Redis: if the guard's keys are lost, step 2 and the
unique constraints still prevent duplicates, and re-aggregation is deterministic. If
Redis is **unreachable**, `tryAcquire` failing is treated as `ACQUIRED` and
`complete`/`release` failures are logged, so ingestion keeps running on the durable
check alone.

`ProcessedEventRepository.record` **must fail on a duplicate event id** (unique
constraint, never `ON CONFLICT DO NOTHING`). This closes the window where a
reservation expires mid-transaction and a redelivery also passes `exists`: the
second transaction to commit rolls back. The reservation TTL must exceed the
longest expected transaction; adapters should store an owner token so
`complete`/`release` never touch a reservation re-acquired by another consumer.
Phase 3: the Redis adapter keeps the token per key *and thread* (a caller is a thread; the
use case acquires and completes on one thread), so two threads of one instance cannot
release or complete each other's reservation.

### Concurrent ingestion of the same group (amended at the phase-2 gate)
Batches that touch the same group can be applied concurrently: by different consumers
(a quote that moved between routes, ADR-0005 rev 3 keys `flight.raw` by route), or by
a consumer and a maintenance task. Without serialization, two
transactions each read the group's stored quotes without the other's uncommitted
quote, and the later commit persists a winner that ignores a cheaper fare (lost
update). Decision: **pessimistic per-group locks**.
- `ProviderOfferRepository.lockGroups(groups)` must be called inside the
  `UnitOfWork`; it holds exclusive, transaction-scoped, re-entrant locks
  (PostgreSQL `pg_advisory_xact_lock(hash(offerId))`, acquired in sorted order).
- `IngestFlightsService` locks the batch's groups **before reading any of them**,
  then, under lock, reads where the batch's quotes are currently stored and locks
  those previous groups too, repeating until the set is stable (a re-quote can move
  a quote between groups).
- The ingestion transaction runs at **READ COMMITTED** (`UnitOfWork` contract).
  Reads issued after the lock must see the previous holder's commit; under
  REPEATABLE READ the snapshot would be taken at the lock statement and the lost
  update would return.
- Lock waits are bounded (`SET LOCAL lock_timeout`, default 5 s): a timeout
  throws, rolls back and the event is redelivered, so one stuck transaction cannot
  stall a group indefinitely.
- A deadlock across those rounds is possible only for two batches that move quotes
  between the same groups in opposite directions: groups found in a later round are
  locked after higher ids already held, so the global sort order holds only within a
  round. PostgreSQL detects the deadlock (40P01) and aborts one transaction; it is
  classified TRANSIENT, rolled back and retried. This costs latency, never correctness.
- Rejected alternatives: SERIALIZABLE isolation (retry storms under the burst
  sizing of ADR-0005), and relying on route keying alone. ADR-0005 rev 3 does key
  `flight.raw` by route, but only to reduce contention: it does not cover quotes
  that move between routes or maintenance writers, so the locks remain the
  correctness mechanism.
- All writers (ingestion, withdrawal, expiry, re-pricing, purge) obey the write
  invariant of ADR-0005 rev 3: a `provider_offer` row changes only under the lock
  of the group it is in, and set-based deletes are restricted to locked groups and
  to the writer's full predicate (withdrawal: provider and route).
- Verified in phase 3 by a Testcontainers test in which an Alpha batch and a Beta
  batch for the same group are ingested concurrently: the cheaper quote wins and
  `offerCount = 2`.

Stale replays and resurrection: handled by ADR-0005 rev 3, issues 1 and 5. The
per-(provider, route) snapshot high-water mark rejects whole batches older than
one already applied. The per-quote `fetched_at` guard drops stale quotes before
aggregation and before any write.

### Cursor codec
`base64url(v1|sort|lastPrice|lastId|filterHash) + "." + base64url(HMAC-SHA256)`.
`filterHash` = first 16 hex chars of SHA-256 over the normalized filters (not the
page size, so clients may change page size between pages). Decoding rejects a bad
signature, an unknown version, a different sort or a different filter hash
(`InvalidCursorException` → HTTP 400). The HMAC secret is configuration.

### Search cache
Cache-aside, key `search:v1:<origin|*>:<destination|*>:<date|*>:<filterHash>:<pageSize>:<cursor|first>`.
After ingestion the affected routes' pages are evicted; the TTL (`flights.search-cache-ttl`, 60 s) bounds
any staleness that remains.
Phase 3 (Redis adapter): eviction is by **generation**, not by key scan. Each route prefix
and the wildcard prefix has a counter `searchgen:v1:<prefix>`. Pages are stored under
`<key>#g<generation>`, and eviction is one `INCR` per changed route plus the wildcard
counter. `SCAN` would walk the whole keyspace, idempotency keys included, on every batch.
Wildcard pages may contain any route, so every eviction drops them too. That is correct, but
under load wildcard pages will rarely be warm; measure it in phase 5 (k6). Counters live 1 day
after their last use, and pages at most half of that, so a restarted counter never exposes an
old page. A search that read the database just before an eviction must not cache its page under the new
generation: `SearchCachePort.lookup` returns the generation it read, and `put` writes only while that generation
is still current (audit fix, quorum #18). Departed offers are excluded at query time (`departure > now`), by
search and by `GET /flights/{offerId}`. The Lua scripts touch keys they do not declare (the
`#g` page keys) and counters in different hash slots: they assume a single Redis node, as in Compose. Redis
Cluster would need hash-tagged keys.

## Consequences
- Every use case is unit-testable with in-memory fakes; no container needed.
- The infrastructure wires `RawOfferPublisher` to Kafka (ADR-0005) or, with
  `flights.pipeline.mode=in-process`, directly to `IngestFlightsUseCase`.
- Expiry of withdrawn provider offers and rate-change re-pricing are done by
  `MaintenanceService` (`expireStaleQuotes`, `repriceOutdatedGroups`; ADR-0005).
