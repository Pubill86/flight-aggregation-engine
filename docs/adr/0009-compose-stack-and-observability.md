# ADR-0009: Compose stack, single origin and observability

- Status: Accepted (phase 5, quorum #15)
- Refines: spec §13 (Docker and deployment), §14 (observability), §12 (performance tests)
- Related: ADR-0005 (pipeline), ADR-0008 (SSE, CORS off by default)

## Context
The brief requires the whole stack to boot with `docker compose up --build`. The Phase 4 gate added three entry
criteria: the dashboard and `/api` on one origin with SSE-safe proxying, the frontend checks inside the build,
and a scripted browser smoke test. The spec also asks for metrics on providers, circuit breakers, retries,
consumer lag, dead letters, cache, database queries and ingestion counters, structured logs with correlation and
provider ids, and measured performance targets.

## Decision
**Images.** One multi-stage `Dockerfile` builds a module of the Maven reactor (`MODULE=infrastructure` or
`mock-providers`) and runs it on a JRE image as a non-root user, with the heap sized from the container limit.
Tests are not run in the image build: `mvn verify` runs them with Testcontainers. The dashboard image runs
`npm test` and `npm run build`, then serves the bundle with nginx.

**One origin.** nginx serves the dashboard and proxies `/api/` to the engine with response buffering off and a
1 h read timeout, so server-sent events pass through and idle streams outlive the 15 s heartbeat. CORS stays off.

**Compose.** PostgreSQL (named volume), Redis (`noeviction`), single-node Kafka (KRaft), one mock container per
provider (`MOCK_PROVIDERS`), the engine and the dashboard. These eight services have health checks; the engine
starts when PostgreSQL, Redis and Kafka are healthy, and the dashboard when the engine is ready. Every service has
CPU and memory limits. PostgreSQL, Redis and Kafka are not published to the host; the other ports are bound to
`127.0.0.1`, since the mocks' fault injection and the engine have no authentication. Prometheus and Grafana run
under the `observability` profile; Grafana is read-only (anonymous viewer, no login form), so its default admin
account cannot add data sources.

**Metrics.** Spring Boot supplies HTTP server and client, JVM, HikariCP and Kafka client metrics (consumer lag
included). The engine adds:

| Metric | Source |
|---|---|
| `flights.provider.calls` (timer by provider and outcome) | Final job outcomes: latency and error rate per provider |
| `flights.provider.retries`, `flights.provider.circuit.*`, `flights.provider.bulkhead.available` | Provider adapters |
| `flights.aggregation.duration` (by status), `flights.aggregation.rejected` | Final job states |
| `flights.ingest.batches`, `flights.ingest.offers` (by stage), `flights.ingest.rejections` (by reason) | Ingestion results |
| `flights.dlq.messages` (by failure class) | Kafka error handler |
| `flights.search.cache` (hit, miss, error) | Search cache decorator |
| `flights.db.queries` (search, find by id) | Read-model repository |

Tag values are bounded (provider ids, statuses, stages, violation codes), never routes or offer ids. The metrics
are recorded by decorators and listeners in the infrastructure layer; the application layer stays free of
Micrometer.

**Logs.** The `X-Correlation-Id` header of a request, or a generated id, goes into the logging context and back
in the response; aggregation jobs inherit it on their worker thread. The Kafka listener sets the batch's
correlation id (the job id), provider and event id. Compose turns on ECS JSON logs, which carry these fields.

**Performance tests.** k6 scenarios against the composed stack, with a SQL seed of up to 1,000,000 offers, a
provider-failure scenario, a duplicate-replay script and a k6 browser smoke test. Targets and assumptions are in
`perf/README.md`.

## Alternatives
- **Separate origins with CORS.** The dashboard would call the engine on another port. It needs CORS for every
  deployment and gives SSE no proxy to test; ADR-0008 keeps CORS off by default.
- **Kafka with an external listener on the host.** Convenient for local tools, but it needs a second advertised
  listener and a fixed host port. `docker compose exec` covers inspection.
- **resilience4j-micrometer binders.** They bind registries; the providers create their breakers directly, so
  three small gauges per provider are simpler than introducing registries.
- **Playwright for the smoke test.** k6 browser keeps one tool for load and browser tests.

## Consequences
- The brief's single-command boot works, with health-ordered start-up and SSE through the proxy.
- Every spec §14 signal is exported in Prometheus format, and logs can be correlated across HTTP, job and
  consumer threads.
- Correlation ids change at the job boundary in the pipeline: consumer logs carry the job id, not the request's
  id. The link is the `202` answer, which carries both the job id and `X-Correlation-Id`; job log lines at
  warning level and above name the job id under the request's id.
- The image build does not run the Java tests; CI must run `mvn verify` before building images.
- Prometheus 3 must scrape with the classic text format (`scrape_protocols`), since the endpoint answers 406 to
  the newer formats.
- Results measured on one laptop with k6 on the same machine are indicative, not capacity planning.
