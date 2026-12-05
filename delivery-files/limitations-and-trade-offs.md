# System limitations and trade-offs

The current limits of the system and the costs of the main decisions. Rationale
for each decision: [architecture-decisions-and-ai-tools.md](architecture-decisions-and-ai-tools.md).

## Delivery status

| Scope | Status |
|-------|--------|
| Domain, application, infrastructure adapters, Kafka pipeline, mock providers (Phases 1–3) | Done; 499 tests at the Phase 3 gate (quorum #10), D3 quorum approved |
| REST API with OpenAPI, SSE, DLQ replay endpoint (Phase 4) | Done; ADR-0008 accepted (#12); 548 backend tests; D3 Phase 4 gate approved (#13) |
| React dashboard (Phase 4) | Done; 48 Vitest tests; checked against the running engine; D3 Phase 4 gate approved (#13) |
| `docker compose up --build`, observability, k6 load tests (Phase 5) | Not started. The brief requires the single-command boot. |
| Kubernetes manifests (Phase 6) | Not started; optional |

## Limitations

### Search and pagination
- **No jump to page *p*.** Keyset pagination only moves forward from a cursor.
- **Pages are not taken from one snapshot.** An offer whose price changes between
  page requests can be skipped or seen twice.
- **Searches without a full route** (origin, destination and date) cannot use the
  route prefix of the search index. Their cost depends on how selective the
  filters are, and their cached pages are dropped on every ingested change.
- **Exact departure date only.** There is no date-range or flexible-date search.
- **Not measured at 1M rows.** Query plans are verified with 200,000 offers
  (`QueryPlanIT`). Latency at 1M rows waits for the Phase 5 k6 scenarios.

### Data freshness and pricing
- **A price can be up to 6 h old.** A quote not confirmed within
  `flights.quote-max-age` (6 h) expires. Until then, the last answer stands.
- **Exchange rates come from configuration.** They are not live: changing them
  means raising `flights.rates-version`, which triggers repricing in maintenance.
- **One selling currency.** All prices are shown and filtered in EUR.
- **Arrival time is not part of the fingerprint.** Two offers that differ only in
  arrival time are merged.

### Pipeline and operations
- **An empty answer withdraws quotes.** A broken provider that answers HTTP 200
  with an empty list withdraws its quotes for that route (open risk, ADR-0005).
- **A persistent transient error stalls its partition.** Such errors retry
  without limit, so the partition waits. This needs consumer-lag alerting, planned
  for Phase 5.
- **Publishing is not atomic with the job record.** A failed publish marks that
  provider `FAILED`; the job does not roll back.
- **Async jobs only.** Clients follow a job over SSE or by polling, then search.
- **Single PostgreSQL instance, 6 partitions per topic.** Batches are keyed by
  route, so a hot route stays on one partition.
- **Redis must run with `noeviction`, and Redis Cluster is not supported yet.**
  The Lua scripts build keys from arguments (items N1 and N2 in quorum log #10).
- **Size limits near 16 MiB.** A dead letter close to 16 MiB may not fit back with
  its failure headers (N3). `max.message.bytes` is applied only when a topic is
  created (N4).
- **The provider contracts are assumptions.** No real mock services were supplied,
  so the [documented contracts](../docs/providers/README.md) are our own.

### HTTP API and live updates
- **No authentication.** The API is open. The dead-letter replay endpoint is
  therefore off by default (`flights.web.admin-enabled`).
- **At most 1,000 open SSE streams per instance** (`flights.web.max-streams`);
  further requests get 503. A client that falls 100 events behind is
  disconnected.
- **No resume after a reconnect.** `Last-Event-ID` is not honored: clients
  re-read the job or re-run the search. Offer changes are delivered at least once,
  so clients de-duplicate by event id.
- **Job streams poll.** Each open job stream re-reads its job every 2 s, so a job
  can be followed from any instance.
- **In-process mode is single-instance for live changes.** Only the instance that
  relays the outbox raises offer changes. Kafka mode serves them on every
  instance.

### Dashboard
- **No end-to-end browser tests.** Components and hooks are tested with Vitest
  against a faked `fetch` and `EventSource`. The flow against the running engine
  was checked by hand.
- **No URL state.** Filters and loaded pages are not kept in the address, so a
  reload starts over.
- **Live changes are applied in place.** A changed price is updated where the
  offer is, without re-sorting. Created or repriced offers that are not loaded are announced
  only when their price falls inside the loaded range and under the max price, and
  the "Lowest price" marker is hidden until a refresh shows them.
- **Live changes know the route, not the other filters.** An offer-change event
  carries no carrier, so a created offer of another carrier can be announced, and
  an updated price can rise above the max price until the next refresh.
- **A reconnect reloads the first page.** Missed changes are not replayed, so the
  list re-queries and pages loaded with "load more" are dropped.
- **A refused stream is reopened after a delay.** After a non-200 answer (503 at
  the stream cap, or a gateway error) the dashboard reopens the change stream
  after 3, 6, 12, then 30 s; it does not read `Retry-After`.
- **Not covered by tests:** keyboard and screen-reader behavior beyond labels and
  roles, races between "load more" and a new search, and browser `EventSource`
  reconnection (the fake only simulates it).

## Trade-offs

| Decision | Benefit | Cost |
|----------|---------|------|
| Keyset pagination | Constant page cost at any depth; stable under concurrent writes | No random page access; pages are not from one snapshot |
| Denormalized `flight_offer` with a `jsonb` aggregate | One indexed read per page, no joins | Search columns must be kept in sync with the payload on every write |
| Cheapest offer recomputed from PostgreSQL in one transaction | One place decides the read model; withdrawals and expiries are consistent | Every batch locks its groups and re-reads their quotes |
| Two Kafka topics instead of five | Fewer hops, serializations and failure modes | No intermediate topics to replay or inspect between steps |
| Redis guard in front of `processed_event` | Duplicates are rejected without a database round trip | Two layers to reason about; the guard is optional, so correctness rests on PostgreSQL alone |
| Transactional outbox | Change events never contradict committed data | Events lag the commit by one relay cycle; a relay failover may re-send a few events |
| Unlimited retries for transient errors | A database outage does not flood the DLQ | Partitions stall while the outage lasts |
| Generation-counter cache eviction | Eviction cost is independent of the keyspace | A wildcard page is dropped on every change; Redis must not evict the counters |
| Snapshot replacement per provider and route | Withdrawn quotes disappear and cannot come back on a replay | An erroneous empty answer withdraws valid quotes |
| One rounding step with `HALF_UP` | Base + markup = final, to the cent | Small statistical bias compared with `HALF_EVEN` |
| Mock providers built in-house | Latency, errors and malformed data can be injected on demand | The contracts may differ from real providers |
| Maven modules + ArchUnit for isolation | The domain cannot depend on a framework | More modules and wiring than a single-module layout |
| Spring MVC on virtual threads instead of WebFlux | Blocking use cases stay simple; idle SSE streams hold no thread | Connections, not threads, limit the number of streams |
| Money as decimal strings in JSON | Clients never round or lose cents | Clients parse a string to do arithmetic |
| A bounded queue and a thread per SSE stream | A slow client never stalls the outbox relay or a consumer | Memory per stream; slow clients are cut off |
| Dashboard state in React hooks, no state library or generated client | Few dependencies; API calls stay in `src/api` | Types in `src/api/types.ts` are kept in step with ADR-0008 by hand |
| Agent quorum before each phase gate | Independent review; 4 vetoes caught real defects | Slower iterations; every change needs evidence and votes |
