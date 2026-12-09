# Architecture decisions and AI tools

The log of architectural decisions and of the AI tooling that produced the code.
Each decision links to the ADR that holds its full rationale; quorum numbers refer
to [`docs/decisions/quorum-log.md`](../docs/decisions/quorum-log.md).

## Architectural decisions

| # | Decision | Why | ADR | Quorum |
|---|----------|-----|-----|--------|
| 1 | Maven multi-module (`domain`, `application`, `infrastructure`, `mock-providers`). `domain` has no compile dependencies. ArchUnit tests enforce the dependency direction. | The brief requires the domain to be isolated from frameworks. Packages alone cannot enforce that; modules and tests can. | [0001](../docs/adr/0001-maven-multi-module-for-domain-isolation.md) | #3 |
| 2 | Two identities: `ItineraryFingerprint` (SHA-256 of a versioned canonical form of the legs) and `OfferGroupKey` (fingerprint + fare attributes). | Identical journeys from different providers must merge, but an Economy and a Business fare must not. | [0002](../docs/adr/0002-itinerary-identity-and-deduplication.md) | #3 |
| 3 | Deterministic cheapest selection: tie-break by `(providerId, providerOfferId)`. | Replays must pick the same winner, or results stop being idempotent and the cache churns. | [0002](../docs/adr/0002-itinerary-identity-and-deduplication.md) | #3 |
| 4 | One selling currency (EUR). Conversion before comparison. Markup applied once, rounding once with `HALF_UP`. `PricingService` is the only factory of `FlightOffer`. | Prices in different currencies cannot be compared, filtered or ordered. A single pricing path makes repricing idempotent. | [0003](../docs/adr/0003-money-currency-and-pricing.md) | #3 |
| 5 | Keyset pagination on `(final_amount, id)` with an HMAC-signed cursor. | Cost stays constant at any page depth, and pages are stable under concurrent writes. See [data-modeling-and-pagination.md](data-modeling-and-pagination.md). | [0004](../docs/adr/0004-keyset-pagination.md) | #3 |
| 6 | Validation reports every violation in a `ValidationResult`; "dead leg" is defined by configurable rules. | Bad provider data is expected input, not an error. The rejections can be counted. | [0006](../docs/adr/0006-itinerary-validation-rules.md) | #3 |
| 7 | Use cases and ports in `application`. Provider fan-out under a 12 s deadline; a failed or slow provider yields a `PARTIAL` job. | The brief requires that one provider dropping out does not block or fail the aggregation. | [0007](../docs/adr/0007-application-layer-ports-and-idempotency.md) | #4–6 |
| 8 | Idempotent ingestion in two layers: a Redis guard (fast, optional) in front of the PostgreSQL `processed_event` table (durable). Per-group advisory locks at READ COMMITTED. | Kafka delivers at least once. Without locks, concurrent batches for the same group can lose an update (finding at #4). | [0007](../docs/adr/0007-application-layer-ports-and-idempotency.md) | #4–6 |
| 9 | Two topics instead of the spec's five: `flight.raw` (key = route) and `flight.aggregated` (key = `offerId`), plus `flight.raw.dlq`. The cheapest offer is recomputed from PostgreSQL in one transaction, and changes leave through a transactional outbox. | The extra hops add latency and failure modes with no benefit. Aggregation needs every stored quote of a group, which PostgreSQL holds. | [0005](../docs/adr/0005-simplified-kafka-pipeline.md) | #7–8 |
| 10 | Snapshot semantics per provider and route: an answer replaces that provider's quotes for the route. Quotes expire after 6 h. Repricing is versioned by `rates_version`. | Withdrawn quotes must disappear and must not come back on a replay (finding at #7). | [0005](../docs/adr/0005-simplified-kafka-pipeline.md) | #7–8 |
| 11 | Error classes in the consumer: non-retryable records go to the DLQ immediately; transient infrastructure errors retry without limit; anything else gets 3 retries, then the DLQ. | A database outage must not drain the topic into the DLQ, and a poison message must not block its partition. | [0005](../docs/adr/0005-simplified-kafka-pipeline.md) | #8 |
| 12 | Search cache eviction by generation counter (one `INCR` per changed route), not by `SCAN`. | Scanning walked the whole Redis keyspace on every batch (HIGH H1 at #9). | [0007](../docs/adr/0007-application-layer-ports-and-idempotency.md) | #9–10 |
| 13 | A 16 MiB size budget end to end (provider body, Kafka record, topic `max.message.bytes`). | Kafka's 1 MB default rejected large provider answers (MEDIUM M1 at #9). | [0005](../docs/adr/0005-simplified-kafka-pipeline.md) | #9–10 |
| 14 | The mock providers are built in-house, with documented contracts and fault injection. | None were provided, and the brief forbids inventing contracts silently. | [providers](../docs/providers/README.md) | #4–6 |
| 15 | REST API on Spring MVC with virtual threads, RFC 9457 problem details, OpenAPI. SSE for job progress and live offer changes: bounded queue per stream, streams capped per instance, job streams re-read the job so any instance can serve them. Money as decimal strings. | The use cases block, so a servlet stack is simpler than reactive. A stalled browser must never stall the pipeline (veto at #11). Clients must never round prices. | [0008](../docs/adr/0008-rest-api-and-sse.md) | #11 (vetoed), #12 |
| 16 | `docker compose up --build` runs the whole stack: one multi-stage image per Maven module, nginx serving the dashboard and proxying `/api` (one origin, buffering off for SSE), health-ordered start-up, resource limits. Business metrics (providers, retries, circuits, ingestion counters, dead letters, cache, queries) and correlation ids in JSON logs; k6 scenarios and a k6 browser smoke test. | The brief's single-command boot; the spec's observability and performance requirements; the Phase 5 entry criteria from the Phase 4 gate. | [0009](../docs/adr/0009-compose-stack-and-observability.md) | D3 approved (#15) |

Other differences from the specification and the phase plan:
[`docs/architecture/design-review.md`](../docs/architecture/design-review.md).

## AI tools

### Tooling

| Tool | Use |
|------|-----|
| Claude Code (desktop app), Claude Opus | The orchestrating session. It reads the specification, delegates to subagents, tallies quorum votes, runs the builds, and writes the documentation. |
| Project subagents in [`.claude/agents/`](../.claude/agents/) | One role-specific system prompt each, with restricted tools and a fixed model (see below). |
| Project skill [`documentation-standards`](../.claude/skills/documentation-standards/SKILL.md) | Rules for JavaDoc, comments, Markdown and ADRs, applied to every documentation change. |
| Project skill [`decision-checkpoint`](../.claude/skills/decision-checkpoint/SKILL.md) | Operations that need the user's explicit approval: database and Redis writes, Git branches, commits and GitHub changes. |
| Hooks in [`.claude/settings.json`](../.claude/settings.json) | Enforce those rules outside the model: ask before restricted commands, format edited Java with Spotless, run the unit tests of changed modules and check their comments before Claude stops. |
| [`CLAUDE.md`](../CLAUDE.md) | Project memory loaded into every session: module rules, conventions, commands. |

### Agent team

| Agent | Model | Tools | Role |
|-------|-------|-------|------|
| `software-architect` | Opus | read, write, web | ADRs, ports, module boundaries; votes on D1, D2, D3, D5 |
| `code-reviewer` | Opus | read only | Independent review; votes on every decision and can veto |
| `qa-engineer` | Sonnet | read, write, shell | Test strategy, Testcontainers ITs; votes on D2, D3, D5 |
| `backend-engineer` | Sonnet | read, write, shell | `domain`, `application`, REST layer |
| `integration-engineer` | Sonnet | read, write, shell | Provider adapters, Kafka, Redis, Resilience4j |
| `data-engineer` | Sonnet | read, write, shell | Schema, Flyway, persistence, query plans |
| `frontend-engineer` | Sonnet | read, write, shell | React dashboard (Phase 4) |
| `devops-engineer` | Sonnet | read, write, shell | Docker, Compose, observability (Phase 5) |

The reviewers run on the stronger model and cannot edit files, so the agents that
write code never approve their own work.

### Quorum protocol

Every non-trivial change is decided by a vote of the agents
([`docs/process/quorum-protocol.md`](../docs/process/quorum-protocol.md)):

- Five decision types (D1 architecture, D2 contract, D3 phase gate, D4
  implementation, D5 disputed finding), each with its own panel and approval rule.
  The author never votes.
- Every vote is a fixed `QUORUM-VOTE` block. A vote without evidence (files read,
  tests run) is invalid.
- Vetoes: an open CRITICAL or HIGH finding, a dependency-direction violation, or a
  failing or skipped test.
- After two rounds without quorum, the decision escalates to the human owner.

Effect so far: 4 of 15 votes were vetoed (#4, #7, #9, #11). Each veto produced a fix
and a regression test before approval.

### Prompting workflow

1. The human owner provides the [brief](../docs/requirements/assignment-brief.md)
   and the derived [specification](../docs/requirements/project-specification.md).
2. The architect reviews the specification for gaps and contradictions and
   proposes ADRs ([design-review.md](../docs/architecture/design-review.md)). D1
   quorum.
3. Per phase, the orchestrator prompts the implementation agents with the
   approved contracts and the TDD rule from `CLAUDE.md`: a failing test first, and a
   base case and a failure case for each rule.
4. A D3 quorum closes the phase. Findings go back to the owning agent, and only
   the delta is re-voted.
5. The human owner approves commit messages and pushes.

## Change log

| Date | Change |
|------|--------|
| 2026-12-03 | Phase 1 approved (domain; 195 tests). ADRs 0001–0004 and 0006 accepted. |
| 2026-12-04 | Phase 2 approved (application, mock providers; 305 tests). ADR-0007 accepted. |
| 2026-12-04 | ADR-0005 rev 3 accepted after a veto on rev 2. |
| 2026-12-04 | Phase 3 approved (infrastructure, Kafka pipeline) after the H1 and M1 fixes. |
| 2026-12-05 | Documentation audit. Delivery files created; 504 tests passing. |
| 2026-12-05 | Phase 4 started: REST API, SSE and OpenAPI (ADR-0008). D2 round 1 vetoed (4 HIGH findings); revision 2 implemented test-first; 546 tests passing. |
| 2026-12-05 | ADR-0008 accepted after round-2 fixes (quorum #12): the SSE overflow close no longer blocks the publisher, job events are ordered under one lock, CORS is off by default. 548 tests passing (corrected to 544 below). |
| 2026-12-05 | React + TypeScript dashboard (`frontend/`): API client, hooks for job, search, live changes and provider health; checked against the running engine. The dashboard needs no CORS: the Vite dev server proxies `/api`. |
| 2026-12-05 | Phase 4 gate approved (quorum #13) after the conditions were fixed: job follow-up ignores stale answers and polls one request at a time, refused change streams are reopened with back-off, non-JSON responses become errors, the "Lowest price" marker only shows when it is provably right. 548 backend and 48 dashboard tests passing. |
| 2026-12-05 | Test-count correction: the backend has 544 tests (infrastructure 97 unit + 84 IT); 548 counted two stale surefire reports. Correction note added to the quorum log. API examples added: `docs/api/curl-examples.md` and a Postman collection. |
| 2026-12-05 | Fixes from live testing: `maxPrice` bounded (1,000,000,000, at most 2 decimals; a huge exponent built a giant filter hash and above PostgreSQL's limit returned an empty page); `/actuator/prometheus` exposed (registry dependency was missing); the raw-offer consumer uses the configured group `flights-ingestion` (the listener id overrode it). ADR-0008 updated. |
| 2026-12-05 | Phase 5 (ADR-0009, proposed): Dockerfiles, `docker-compose.yml` with nginx single origin, Prometheus and Grafana profile; metrics and correlation ids; k6 scenarios up to 1M offers and a browser smoke test (`perf/`). Dashboard fix: an empty list loads the offers ingested after the job ended instead of announcing them. |
| 2026-12-05 | Phase 5 gate approved (quorum #14–15); ADR-0009 accepted. Compose ports bound to `127.0.0.1` and Grafana read-only; the perf seed keeps the current rates version so maintenance no longer removes seeded rows; the dashboard drops a pending empty-list reload on a new search or unmount. New `docs/architecture/data-model.md`: tables, Kafka topics, Redis keys and API contracts with diagrams. 560 backend and 53 dashboard tests passing. |
| 2026-12-05 | Supported airports: `flights.airports` lists the airports accepted (the mock providers' 16 plus the 9 of the performance seed); `GET /api/v1/airports` returns it, and aggregation and search reject other codes with 400 "is not a supported airport" (ADR-0008 updated; fixes the accepted-unknown-airport finding). Dashboard: a swap button for origin and destination, and "Invalid airport code" as soon as an unsupported code is typed. 569 backend and 60 dashboard tests passing. |
| 2026-12-06 | Supported carriers: `flights.carriers` lists the carriers accepted as the search filter (the mock providers' 10 plus AZ of the performance seed); `GET /api/v1/carriers` returns it, and search rejects other codes with 400 "is not a supported carrier" (ADR-0008 updated; D2 approved 4/4, quorum #16). Dashboard: "Invalid carrier code" as soon as an unsupported code is typed; codes typed before a list loads are checked when it arrives; server route errors are hidden after a swap or edit. 578 backend and 66 dashboard tests passing. |
| 2026-12-06 | Architecture trade-offs document (`docs/architecture/architecture-trade-offs.md`): port contracts and SOLID, Kafka/PostgreSQL/Redis roles and failure behavior, resilience mechanisms with their configured values, and performance, functional and data-modeling trade-offs. Linked from README, SOLUTION and limitations. Documentation only. |
| 2026-12-06 | Provider per-attempt timeout 5 s → 5.5 s (`flights.providers.per-attempt-timeout`, `ProviderProperties` default), as budgeted in ADR-0007 (5.5 s × 2 + 0.5 s = 11.5 s ≤ 12 s). At 5 s, answers at the top of the documented latency range (4.9–5 s) were cut off on both attempts and the provider was reported FAILED; with 5.5 s, 6 of 6 jobs with Gamma at 4900–5000 ms completed. New test `defaultsCoverSlowestProvider`. 579 backend and 66 dashboard tests passing. |
| 2026-12-06 | REST error contract (audit findings; D2 approved 5/5, quorum #17): search rejects `currency` without `maxPrice` with 400 "only allowed with maxPrice", as ADR-0008 already specified; a parameter of the wrong type gets a client-facing message ("must be a number", "must be a whole number", "must be a date in YYYY-MM-DD format") instead of a Java type name; dead-letter replay answers `eventId: null` instead of `""` for a record without `x-event-id`. ADR-0008 and the curl examples updated. 585 backend and 66 dashboard tests passing. |
| 2026-12-06 | Audit fixes (eight-agent audit; quorum #18): (1) a page read from the database before an eviction is no longer cached under the new generation: `SearchCachePort.lookup` returns the generation and `put` writes only while it is current (port contract changed); (2) the abandoned-job window now covers the longest queue wait (228 s instead of 72 s), and an executor whose RUNNING write is refused stops without calling providers, so a job reported FAILED never ingests offers; (3) Gamma answers are capped at 16 MiB like Alpha and Beta; (4) `GET /flights/{offerId}` returns 404 for a departed offer, as search hides it; (5) the provider timeout figures in `functional-flows.html` and the Postman collection now say 5.5 s and 11.5 s. ADR-0005, 0007, 0008, trade-offs, data model and provider docs updated. 594 backend and 66 dashboard tests passing. |
| 2026-12-06 | Backpressure explained in `limitations-and-trade-offs.md`: it comes from pull-based consumption with manual acks (lag waits on Kafka's disk, `nack` pauses partitions, back-offs stay below `max.poll.interval.ms`) and bounded admission (503 on the aggregation queue, per-provider bulkhead, SSE stream and buffer limits); partition pausing around an internal queue, broker quotas, lag-driven 429s and single-flight search are left out with reasons; the outbox relay holding its transaction during the Kafka send is listed as a limit. Documentation only. |
| 2026-12-09 | Claude Code hooks (`.claude/settings.json`, scripts in `.claude/hooks/`): a guard asks the user before database, Redis, Git branch, commit, GitHub and deployment commands; edited Java files are formatted with Spotless (palantir-java-format, added to the root POM and run on demand only, not by the build); before Claude stops, the unit tests of the changed modules run and the changed files' comments are checked against the documentation standards. Tooling only; no runtime change. |
