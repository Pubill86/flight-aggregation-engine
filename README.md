# flight-aggregation-engine

Flight offer aggregation engine for an online travel agency. It queries several
flight providers in parallel, normalizes and validates their offers,
deduplicates them by itinerary fingerprint, keeps the cheapest offer per
itinerary and fare, applies the markup once, and serves keyset-paginated search
results from PostgreSQL behind a Redis cache.

## Capabilities

- Parallel fan-out to the providers under one deadline, with a timeout, retries and a
  circuit breaker on each provider. A slow or failing provider gives a `PARTIAL`
  job, not a failed one.
- Normalization and validation of offers. Unusable data is reported as
  violations and rejected. See [ADR-0006](docs/adr/0006-itinerary-validation-rules.md).
- Deduplication by itinerary fingerprint and fare attributes, with a
  deterministic cheapest-offer selection. See [ADR-0002](docs/adr/0002-itinerary-identity-and-deduplication.md).
- Currency conversion into one selling currency, and markup applied once with a
  single rounding step. See [ADR-0003](docs/adr/0003-money-currency-and-pricing.md).
- Idempotent ingestion through Kafka, with a transactional outbox and dead-letter
  topics. See [ADR-0005](docs/adr/0005-simplified-kafka-pipeline.md) and
  [ADR-0007](docs/adr/0007-application-layer-ports-and-idempotency.md).
- Keyset pagination with signed cursors. See [ADR-0004](docs/adr/0004-keyset-pagination.md).
- REST API with OpenAPI, and server-sent events for job progress and live price
  changes. See [ADR-0008](docs/adr/0008-rest-api-and-sse.md).
- React dashboard: search and filters, final prices with the cheapest-offer
  badges, "load more" pagination, job progress with a partial-results banner,
  provider health and live price updates.

Docker Compose and observability come next (Phase 5). See the phase plan in
[design-review.md](docs/architecture/design-review.md#3-phase-plan).

## Technology stack

Java 25, Spring Boot 4.2, Maven multi-module, Apache Kafka, Redis, PostgreSQL
with Flyway, Resilience4j, and Testcontainers for integration tests. The
dashboard uses React 19, TypeScript, Vite and Vitest.

| Module | Role |
|--------|------|
| `domain` | Business rules in plain Java with no dependencies ([ADR-0001](docs/adr/0001-maven-multi-module-for-domain-isolation.md)). |
| `application` | Use cases and ports. |
| `infrastructure` | Spring Boot application and adapters: REST and SSE, providers, Kafka, Redis, PostgreSQL. |
| `mock-providers` | Test double for the Alpha (JSON), Beta (XML) and Gamma (CSV) providers. See [docs/providers](docs/providers/README.md). |
| `frontend` | React + TypeScript dashboard. It is not a Maven module: API calls in `src/api`, state in `src/hooks`, UI in `src/components`. |

## Prerequisites

- JDK 25 and Maven 3.6.3 or later.
- Docker, for the Testcontainers integration tests.
- PostgreSQL, Redis and Kafka, to run the application locally.
- Node.js 22 for the dashboard, or Docker (the commands below run npm in the `node:22-alpine` image).

## Build and run

```
mvn -q verify                                                              # build and all tests (Docker required for *IT)
mvn -pl mock-providers spring-boot:run                                     # provider mocks on :8090
mvn -pl infrastructure spring-boot:run -Dspring-boot.run.profiles=local    # the engine
```

Dashboard, on :5173. The Vite dev server proxies `/api` to `API_PROXY_TARGET` (default `http://localhost:8080`) and listens on `DEV_HOST` (default `localhost`). `VITE_API_BASE` (default empty, same origin) points a build at another API origin:

```
cd frontend && npm install && npm run dev     # or: npm test, npm run build
# without Node.js: node_modules stays in a Docker volume
docker run --rm -p 5173:5173 -e API_PROXY_TARGET=http://host.docker.internal:8080 -e DEV_HOST=0.0.0.0 -v "$PWD/frontend:/app" -v fae-frontend-node-modules:/app/node_modules -w /app node:22-alpine sh -c "npm install && npm run dev"
```

## Configuration

The settings live in `infrastructure/src/main/resources/application.yml`. You can override them with these environment variables:

| Variable | Default | Purpose |
|----------|---------|---------|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | `jdbc:postgresql://localhost:5432/flights`, `flights`, empty | PostgreSQL connection |
| `REDIS_HOST`, `REDIS_PORT` | `localhost`, `6379` | Redis connection |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka brokers |
| `PIPELINE_MODE` | `kafka` | `kafka`, or `in-process` (no broker) |
| `CURSOR_SECRET` | none (required) | HMAC key for the pagination cursors |
| `MOCK_ALPHA_URL`, `MOCK_BETA_URL`, `MOCK_GAMMA_URL` | `http://localhost:8090` | Provider base URLs |
| `WEB_ALLOWED_ORIGINS` | none (`http://localhost:5173` in the `local` profile) | Comma-separated browser origins allowed by CORS; empty disables CORS. The dashboard does not need it (same origin through the dev proxy); it serves only a dashboard built with `VITE_API_BASE` pointing at the API |
| `ADMIN_ENABLED` | `false` | Enables the dead-letter replay endpoint, which has no authentication |

The `local` profile supplies a development database password and cursor secret.
Pricing (selling currency, markup, exchange rates) and the provider deadline,
timeouts and retries are set under `flights.*` in the same file.

## API

The engine listens on port 8080. Interactive documentation is at `/swagger-ui.html`, and
the OpenAPI document is at `/v3/api-docs`. Errors are RFC 9457 problem details.

| Endpoint | Purpose |
|----------|---------|
| `POST /api/v1/aggregation/search` | Start a job that queries every provider for one route and date |
| `GET /api/v1/aggregation/{jobId}` | Job status, with each provider's outcome |
| `GET /api/v1/aggregation/{jobId}/events` | Job progress as server-sent events |
| `GET /api/v1/flights/search` | Search offers: filters, sort, keyset pagination |
| `GET /api/v1/flights/{offerId}` | One offer |
| `GET /api/v1/flights/changes` | Live price changes as server-sent events |
| `GET /api/v1/providers/health` | Circuit-breaker state of each provider |

```
curl -X POST localhost:8080/api/v1/aggregation/search -H "Content-Type: application/json" \
     -d '{"origin":"MAD","destination":"JFK","departureDate":"2027-01-15"}'
curl "localhost:8080/api/v1/flights/search?origin=MAD&destination=JFK&departureDate=2027-01-15&pageSize=20"
```

## Further reading

- [SOLUTION.md](delivery-files/SOLUTION.md): delivery summary — decisions, AI tools, data modeling and pagination, limitations.
- [CLAUDE.md](CLAUDE.md): module rules and coding conventions.
- [Design review](docs/architecture/design-review.md): differences from the specification, and the phase plan.
- [ADRs](docs/adr/): architecture decisions.
