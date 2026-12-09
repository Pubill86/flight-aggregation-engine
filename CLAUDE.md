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
infrastructure  ──►  application  ──►  domain
```
- `domain` – plain Java 25. **No compile dependencies at all** (enforced by the
  POM and by ArchUnit tests). Only `java.*` imports.
- `application` – use cases and ports. Depends on `domain` only.
- `infrastructure` – Spring Boot app and adapters (REST and SSE, providers, Kafka,
  Redis, PostgreSQL).
- `mock-providers` – standalone Spring Boot test double serving Alpha (JSON),
  Beta (XML) and Gamma (CSV) as documented in `docs/providers/README.md`, with
  fault injection (`PUT /admin/faults`). No other module depends on it.
- `frontend` – React + TypeScript dashboard (Vite, Vitest); not a Maven module. API
  calls only in `src/api`, state in `src/hooks`, UI in `src/components`. It never
  applies business rules or decodes cursors.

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
- Documentation: every document, JavaDoc, TSDoc and code comment in the project
  (all modules, `frontend`, `docs/`, `delivery-files/`, `perf/`, scripts and
  configuration files) follows the `documentation-standards` skill, whether
  written, edited or reviewed.

## Commands
```
mvn -q verify                 # build + all tests
mvn -pl domain test           # domain unit tests only
mvn spotless:apply            # format Java with palantir-java-format (not run by the build)
mvn -pl mock-providers spring-boot:run   # provider mocks on :8090
mvn -pl infrastructure spring-boot:run -Dspring-boot.run.profiles=local   # the app (needs PostgreSQL, Redis, Kafka)
cd frontend && npm test && npm run build   # dashboard tests and type-check (Node 22, or the node:22-alpine image)
docker compose up --build     # full stack: dashboard :3000, engine :8080, mocks :8091-8093
docker compose --profile observability up --build   # plus Prometheus :9090 and Grafana :3001
```
- Performance and browser smoke tests: `perf/README.md` (k6 in Docker, on the Compose network).
- `*IT` classes (failsafe, `mvn verify`) use Testcontainers: Docker must be running.
  The system ITs give each test class its own database and Redis db.
- `flights.pipeline.mode`: `kafka` (default) or `in-process` (no broker).
- `flights.cursor-secret` is required; the `local` profile supplies a development value.

## Delivery files
`delivery-files/` holds the hiring deliverables: `SOLUTION.md` and the three
files it links to (decisions and AI tools, data modeling and pagination,
limitations and trade-offs). Any change to structure, behavior, a core decision
or a contract (ports, schema, events, REST API, provider contracts) must update
the affected delivery files in the same change, following the
`documentation-standards` skill. Add a row to the change log in
`architecture-decisions-and-ai-tools.md` for each such change.

## Restricted operations: mandatory user approval
Claude Code MUST obtain explicit user approval before:
- Modifying any database or applying migrations.
- Modifying Redis data or configuration.
- Creating, switching, merging, rebasing or deleting Git branches.
- Creating or amending commits.
- Pushing, force-pushing or modifying GitHub repository state.
- Triggering deployments or releases.

These restrictions apply regardless of permission mode or other autonomy settings.
Read-only inspection and preparation are permitted. Approval for one operation does
not authorize other operations.

## Decision-making policy
Follow `.claude/skills/decision-checkpoint/SKILL.md`.

Consult the user before making critical, high-impact, irreversible or
requirement-ambiguous decisions. Proceed autonomously with routine, low-risk
implementation details. Do not silently make significant architectural, business,
security, data or API decisions.

## Hooks
`.claude/settings.json` runs these PowerShell scripts from `.claude/hooks/`:
- `guard-sensitive-operations.ps1` (before Bash and PowerShell): asks the user
  before the restricted operations above. A regex check: a command that only
  mentions one in its text is asked about too.
- `format-java.ps1` (after Edit and Write): formats the edited `.java` file with
  Spotless, offline, and queues it for the Stop hooks.
- `run-unit-tests.ps1` (on Stop): runs `mvn -o test -pl <changed modules> -am`;
  a failure blocks the stop, at most 3 times in a row.
- `check-java-docs.ps1` (on Stop): checks the comments of the changed Java files
  against the mechanical rules of the `documentation-standards` skill.

Java changed through Bash (sed, scripts) bypasses the formatter and both Stop hooks.
