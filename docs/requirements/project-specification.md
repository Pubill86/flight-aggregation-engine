# Project: Flight Aggregation & Cache Optimization System

## 1. Role and Objective

Act as a Senior Software Architect and Senior Java Developer. Design and implement a production-oriented Flight Aggregation & Cache Optimization System for an Online Travel Agency (OTA).

The system must aggregate flight itineraries from three external mock Global Distribution System (GDS) providers, normalize their different data formats, validate and deduplicate itineraries, select the cheapest offer, apply a 5% operational markup, and expose a high-performance search API with a frontend dashboard.

The solution must follow Clean Architecture, Domain-Driven Design (DDD), SOLID principles, and event-driven architecture.

Prioritize clean code, maintainability, testability, scalability, and resiliency.

## 2. Mandatory Technology Stack

Use the following technologies:

- Java 25
- Spring Boot 4
- Maven
- JUnit 5 and Mockito for testing
- Apache Kafka for asynchronous messaging
- Redis for distributed caching and idempotency
- PostgreSQL as the durable source of truth
- Spring WebClient for external provider integration
- Resilience4j for circuit breakers, retries, timeouts, and bulkheads
- React + TypeScript for the frontend
- Docker and Docker Compose for containerization
- Kubernetes-ready architecture, with Kubernetes manifests or Helm charts if appropriate
- Testcontainers for integration testing
- Micrometer and Spring Boot Actuator for observability
- OpenAPI/Swagger for API documentation

Use compatible dependency versions for Spring Boot 4 and Java 25. Avoid deprecated APIs.

## 3. Business Context and Functional Requirements

### 3.1 Multi-provider integration

Integrate three external mock providers:

- Mock-Alpha: returns raw JSON lists.
- Mock-Beta: returns deeply nested XML structures.
- Mock-Gamma: returns comma-separated string streams (CSV).

Implement an independent adapter for each provider.

Each adapter must:
- Call its provider asynchronously.
- Parse the provider-specific response.
- Convert the response into a canonical domain model.
- Handle malformed responses and provider errors independently.
- Support timeouts and retry policies.

Query all three providers concurrently. The system must continue operating if one or more providers fail, returning partial results from the available providers.

Use configurable provider URLs, timeouts, and resiliency settings.

### 3.2 Domain model and normalization

Design a canonical domain model containing at least:

- FlightLeg
- Itinerary
- ProviderOffer
- FlightOffer
- SearchCriteria

An itinerary must contain an ordered list of flight legs.

Each flight leg must include:
- Airline code
- Flight number
- Origin airport
- Destination airport
- Departure timestamp
- Arrival timestamp

Provider offers must include provider identity, provider offer ID, itinerary, base price, and currency.

Keep the domain model independent of Spring, Kafka, Redis, PostgreSQL, and external provider DTOs.

### 3.3 Deduplication

Identify identical itineraries based on:

- Airline code
- Flight number
- Origin and destination
- Departure timestamp
- Ordered sequence of connections

Generate a deterministic itinerary fingerprint using a canonical representation and SHA-256.

The fingerprint must:
- Be independent of provider identity and price.
- Preserve the ordered sequence of legs.
- Be used for deduplication, persistence constraints, and Kafka partitioning where appropriate.

If multiple providers offer the same itinerary, select the cheapest valid base-price offer.

Do not consider offers identical if their itinerary identity differs.

Consider fare attributes such as cabin class, baggage allowance, refundability, and fare rules if provided by the mock APIs, to avoid incorrectly merging commercially different offers.

### 3.4 Pricing

Apply a default operational markup of 5%.

Pricing formula:

finalPrice = basePrice × 1.05

Use BigDecimal for all monetary calculations and apply a consistent currency rounding policy.

Centralize pricing in a domain PricingService. Never apply markup inside provider adapters.

The markup must be applied exactly once, after selecting the cheapest valid offer.

### 3.5 Itinerary validation

Implement domain validation to filter out invalid itineraries, including:

- Dead legs or unusable flight data.
- Missing airline codes or flight numbers.
- Invalid origin/destination airports.
- Origin equal to destination.
- Arrival before or equal to departure.
- Invalid connection sequences.
- Connections where the previous destination does not match the next origin.
- Connections below a configurable minimum connection time.
- Excessively long layovers according to configurable rules.
- Invalid prices or unsupported currencies.

Keep validation rules configurable where business rules may vary.

## 4. Architecture Requirements

Implement Clean Architecture / Hexagonal Architecture with clear separation between:

### Domain Layer
- Entities and value objects.
- Business rules.
- Pricing service.
- Deduplication service.
- Itinerary validation.
- Domain policies.

### Application Layer
- SearchFlightsUseCase.
- AggregateFlightsUseCase.
- IngestFlightsUseCase.
- Application services.
- Input and output ports.
- DTOs.

### Infrastructure Layer
- Provider adapters.
- Kafka producers and consumers.
- Redis adapters.
- PostgreSQL repositories.
- WebClient configuration.
- Resilience configuration.

### Interface Layer
- REST controllers.
- API request/response DTOs.
- Exception handling.

The domain layer must not depend on infrastructure or framework-specific classes.

Initially, use a modular monolith with logically separated packages. Keep it Kubernetes-ready and allow the API and Kafka consumers to be deployed independently in the future.

## 5. Kafka and Event-Driven Processing

Implement an asynchronous ingestion and processing pipeline using Kafka.

Recommended topics:

- flight.raw
- flight.normalized
- flight.validated
- flight.aggregated
- flight.dlq

The pipeline must support:

1. Provider ingestion.
2. Raw event publication.
3. Normalization.
4. Validation.
5. Deduplication.
6. Cheapest-offer selection.
7. Pricing.
8. PostgreSQL persistence.
9. Cache updates.

Use Kafka message keys based on provider ID or ingestion batch ID for raw events and itinerary fingerprint for normalized and aggregated events.

Implement:
- At-least-once delivery.
- Idempotent consumers.
- Retry handling.
- Dead Letter Queue (DLQ).
- Consumer recovery.
- Transactional outbox pattern for reliable PostgreSQL-to-Kafka event publication where necessary.

Do not assume Kafka transactions alone provide atomic consistency across Kafka, PostgreSQL, and Redis.

Ensure repeated events do not produce duplicate business records or apply the markup multiple times.

## 6. Redis Distributed Cache and Idempotency

Use Redis for the following purposes:

### Search Cache
Cache frequently requested flight searches.

Cache keys must include normalized search criteria, such as:
- Origin
- Destination
- Departure date
- Maximum price
- Carrier
- Sort order
- Pagination cursor

Use configurable TTLs, initially around 30–120 seconds for search results.

Implement cache invalidation or refresh when itinerary prices change.

### Idempotency
Implement distributed idempotency using atomic Redis operations, such as SET NX with TTL.

Use stable event IDs and idempotency keys.

Redis must act as a fast idempotency guard, not as the only source of correctness.

Enforce durable uniqueness in PostgreSQL using appropriate unique constraints, including:
- Provider ID + provider offer ID.
- Itinerary fingerprint.

Ensure idempotency reservations can recover from failures and are not permanently marked processed before successful database commits.

### Distributed Coordination
Use Redis locks only where necessary, with:
- Atomic acquisition.
- TTL.
- Ownership tokens.
- Safe release.
- Failure recovery.

Avoid unnecessary distributed locking.

## 7. Resiliency Requirements

Implement provider-level resiliency using Resilience4j.

Each provider must have independent configurations for:

- Timeout.
- Retry.
- Circuit breaker.
- Bulkhead.
- Fallback.

Initial configurable values:

- Provider timeout: 2–4 seconds.
- Overall aggregation deadline: approximately 4–5 seconds.
- Retry attempts: 2 additional attempts.
- Exponential backoff with jitter.
- Circuit breaker failure threshold: approximately 50%.
- Circuit breaker sliding window: 20 requests.
- Circuit breaker open duration: approximately 30 seconds.

These are initial defaults and must be configurable.

Retry only transient errors, such as HTTP 500, 502, 503, 504, connection resets, and temporary network failures.

Do not retry non-transient errors such as HTTP 400, 401, 403, or invalid request payloads.

Provide partial results if one provider fails.

Avoid cascading failures and resource exhaustion.

Implement a DLQ for messages that fail processing after exhausting retries. Include event ID, provider ID, original payload, failure reason, retry count, timestamp, and correlation ID.

## 8. Multithreading and Performance

Use appropriate concurrency strategies:

- WebClient + Reactor for non-blocking external provider calls.
- Concurrent Kafka consumers for event processing.
- Bounded worker pools for CPU-intensive processing.
- Controlled concurrency for batch ingestion.
- Java 25 virtual threads where appropriate for blocking I/O workloads.

Avoid unnecessary mixing of concurrency models.

The system must support an inventory profile of 100,000 to 1,000,000 flight combinations daily.

Design for peak ingestion bursts rather than relying only on daily average throughput.

Optimize:
- Kafka partitioning.
- Consumer concurrency.
- Database batch writes.
- Connection pooling.
- Database indexes.
- Redis cache hit rate.
- Search query execution.

## 9. PostgreSQL Persistence

Use PostgreSQL as the durable source of truth.

Design an optimized relational schema including at least:

- Itinerary
- FlightLeg
- ProviderOffer
- Provider
- AggregationJob, if needed
- OutboxEvent
- ProcessedEvent, if needed

Use appropriate primary keys, foreign keys, unique constraints, and indexes.

Recommended search indexes should support:
- Origin
- Destination
- Carrier
- Final price
- Itinerary ID
- Departure date

Use database migrations, preferably Flyway.

Consider batch inserts and updates.

Evaluate partitioning by departure date only if performance testing demonstrates a need.

## 10. Search API

Implement REST endpoints with versioning.

Required endpoints:

- GET /api/v1/flights/search
- GET /api/v1/flights/{itineraryId}
- POST /api/v1/aggregation/search
- GET /api/v1/aggregation/{jobId}
- GET /api/v1/providers/health
- GET /actuator/health

Search filters must include:

- Origin
- Destination
- Departure date
- Maximum price
- Carrier

Support sorting by price and deterministic ordering.

Use Keyset Pagination instead of Offset Pagination for high-volume search.

The cursor must include the last record's sort values and a deterministic tie-breaker, such as itinerary ID.

Explain the choice of keyset pagination in the documentation, including its advantages for deep pagination and indexed queries.

Implement cursor validation, consistent ordering, and appropriate handling of changing prices.

Provide standardized API responses and error handling.

Document the API with OpenAPI/Swagger.

## 11. Frontend Dashboard

Implement a React + TypeScript dashboard.

The frontend must provide:

- Flight search form.
- Origin and destination filters.
- Departure date selection.
- Maximum price filter.
- Carrier filter.
- Flight itinerary result list.
- Final price visualization.
- Cheapest offer indication.
- Cursor-based pagination.
- Loading and error states.
- Partial results indication when providers fail.
- Provider health information.
- Real-time updates.

Use REST for search and Server-Sent Events (SSE) for notifying the frontend of asynchronous aggregation updates where appropriate.

Keep the frontend architecture maintainable and separate API communication from UI components.

## 12. Testing Requirements

Use JUnit 5 and Mockito.

Implement:

### Unit Tests
- Pricing calculation.
- Itinerary fingerprint generation.
- Deduplication.
- Cheapest-offer selection.
- Connection validation.
- Dead-leg filtering.
- Currency and rounding rules.
- Idempotency logic.

### Integration Tests
Use Testcontainers for:
- Kafka.
- Redis.
- PostgreSQL.

Test:
- Event ingestion.
- Kafka consumer processing.
- Persistence.
- Cache behavior.
- Idempotency.
- DLQ.
- Outbox pattern.
- Consumer restart and replay.

### Provider Contract Tests
Test all three adapters independently for:
- Valid JSON.
- Valid XML.
- Valid CSV.
- Malformed payloads.
- Missing fields.
- HTTP 500.
- Timeouts.
- Unexpected response formats.

### Performance Tests
Include scenarios for:
- 100,000 flight combinations.
- 1,000,000 flight combinations.
- Concurrent search requests.
- Redis cache hits.
- Deep keyset pagination.
- Kafka consumer lag.
- Duplicate event replay.
- Provider failures.

Use Gatling or k6 if appropriate.

Define measurable performance targets and explain the assumptions used.

## 13. Docker and Deployment

The complete local stack must start with:

docker compose up --build

Docker Compose must include:

- Backend.
- Frontend.
- PostgreSQL.
- Redis.
- Kafka.
- Mock-Alpha.
- Mock-Beta.
- Mock-Gamma.

Integrate the provided mock API containers if they already exist.

Implement:
- Health checks.
- Startup dependencies.
- Persistent PostgreSQL storage.
- Environment-based configuration.
- Kafka listener configuration.
- Configurable provider URLs.
- Docker networking.
- Appropriate resource limits.

Provide Kubernetes-ready deployment configuration where appropriate, including:
- Deployments.
- Services.
- ConfigMaps.
- Secrets.
- Ingress.
- Horizontal Pod Autoscaling.
- Kafka consumer scaling strategy.

Kubernetes is optional for local execution but should be supported as a production deployment target.

## 14. Observability

Implement Spring Boot Actuator and Micrometer.

Expose metrics for:

- Provider latency.
- Provider error rate.
- Circuit breaker status.
- Retry counts.
- Kafka consumer lag.
- Kafka DLQ message count.
- Redis cache hit/miss ratio.
- Database query latency.
- Search API response time.
- Aggregation processing time.
- Number of ingested, validated, rejected, and deduplicated offers.

Include structured logging with correlation IDs and provider IDs.

Optionally provide Prometheus and Grafana configuration.

## 15. Deliverables

Generate a complete, runnable project containing:

1. Maven project structure.
2. Complete Java source code.
3. Domain and application layers.
4. Provider adapters for Alpha, Beta, and Gamma.
5. Kafka producers, consumers, and topic configuration.
6. Redis caching and idempotency implementation.
7. PostgreSQL entities, repositories, schema, and migrations.
8. REST API controllers.
9. Frontend React + TypeScript implementation.
10. Unit tests.
11. Integration tests.
12. Provider contract tests.
13. Dockerfiles.
14. docker-compose.yml.
15. Kubernetes deployment manifests or Helm chart, if appropriate.
16. application configuration files.
17. OpenAPI documentation.
18. README.md with setup, architecture, testing, and execution instructions.
19. Architecture diagrams.
20. Architecture Decision Records (ADRs) documenting major design choices.

## 16. Implementation Instructions

Implement the project incrementally and ensure that every stage is runnable and testable.

Start by presenting:
- The architecture overview.
- The package structure.
- The Maven dependency configuration.
- The domain model.
- The implementation plan.

Then implement each component with complete, compilable code.

Do not provide pseudocode for components that are expected to be implemented.

Avoid unnecessary abstractions and premature microservice decomposition.

Ensure that all dependencies are compatible with Java 25 and Spring Boot 4.

If provider API specifications, endpoints, or response samples are missing, explicitly identify the missing information and use clearly documented assumptions. Do not invent provider contracts silently.

The final project must compile, pass its tests, and boot locally using:

docker compose up --build

Prioritize correctness, idempotency, resiliency, maintainability, and realistic performance over unnecessary complexity.