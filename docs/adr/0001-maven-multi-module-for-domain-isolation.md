# ADR-0001: Maven multi-module to enforce domain isolation

- Status: Accepted (phase 1)
- Deviates from: spec §4 "logically separated packages"

## Context
The brief requires the core domain to be isolated "entirely from third-party
frameworks, network clients, and database components". Packages inside one
Maven module only isolate by convention: any class can import Spring or Jackson
and the compiler will accept it.

## Decision
A Maven reactor with one module per ring:

| Module | Depends on | Contains |
|--------|-----------|----------|
| `domain` | nothing (JDK only) | entities, value objects, domain services, policies |
| `application` | `domain` | use cases, input/output ports, cursor codec |
| `infrastructure` | `application`, Spring Boot | adapters, REST, configuration, `main` |
| `mock-providers` | Spring Boot | the three mock GDS servers (not part of the product) |

The parent POM is `spring-boot-starter-parent` for version management only;
inheriting it adds **no** dependencies to `domain`. An ArchUnit test in `domain`
additionally fails the build if any class imports outside `java.*`.

Still a modular monolith (one deployable): API and Kafka consumers can be split
into separate deployments later by Spring profiles without changing modules.

## Alternatives
- Single module + ArchUnit only: enforcement happens at test time, IDEs still
  offer framework imports. Rejected.
- Java Platform Module System (`module-info.java`): strong, but friction with
  Spring reflection and test tooling. Rejected for now.

## Consequences
- Compile-time guarantee of the dependency rule.
- Slightly more POM boilerplate.
