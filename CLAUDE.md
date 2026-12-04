# CLAUDE.md – flight-aggregation-engine

OTA Flight Aggregation & Cache Optimization System. Java 25, Spring Boot 4.2,
Maven multi-module, Kafka, Redis, PostgreSQL, React + TypeScript.

## Read first
- `docs/requirements/assignment-brief.md` – the hiring brief (authority on *what*).
- `docs/requirements/project-specification.md` – master specification (*how*).
- `docs/architecture/design-review.md` – review of the spec, deviations, phase plan.
- `docs/adr/` – architecture decisions. They override the specification where they
  explicitly say so.
- `docs/process/quorum-protocol.md` – how the agent team in `.claude/agents/`
  decides. Every phase gate needs a D3 quorum.

## Modules and dependency rule
```
bootstrap/infrastructure  ──►  application  ──►  domain
```
- `domain` – plain Java 25. **No compile dependencies at all** (enforced by the
  POM and by ArchUnit tests). Only `java.*` imports.
- `application` – use cases and ports. Depends on `domain` only.
- `infrastructure` – Spring Boot app, adapters (REST, providers, Kafka, Redis,
  PostgreSQL). Added in later phases.
- `mock-providers` – standalone Spring Boot test double serving Alpha (JSON),
  Beta (XML) and Gamma (CSV) as documented in `docs/providers/README.md`, with
  fault injection (`PUT /admin/faults`). No other module depends on it.

## Conventions
- TDD: write the failing test first; each business rule has a base case and a
  failure case.
- Value objects are `record`s that validate in the compact constructor and throw
  `IllegalArgumentException`/`NullPointerException` for invalid input.
- Invalid *business data* (e.g. a dead leg from a provider) is not an exception:
  it is reported as `ValidationResult` violations.
- Money: `BigDecimal` only, rounding policy in ADR-0003. Never `double`.
- Time: `OffsetDateTime` from providers, `Instant` for identity/fingerprints.
  Inject `java.time.Clock`; never call `now()` without one.
- Tests: JUnit Jupiter + AssertJ, `@DisplayName` in plain English, nested classes
  per rule.

## Commands
```
mvn -q verify                 # build + all tests
mvn -pl domain test           # domain unit tests only
mvn -pl mock-providers spring-boot:run   # provider mocks on :8090
mvn -pl infrastructure spring-boot:run -Dspring-boot.run.profiles=local   # the app (needs PostgreSQL, Redis, Kafka)
```
- `*IT` classes (failsafe, `mvn verify`) use Testcontainers: Docker must be running.
  The system ITs give each test class its own database and Redis db.
- `flights.pipeline.mode`: `kafka` (default) or `in-process` (no broker).
- `flights.cursor-secret` is required; the `local` profile supplies a development value.
