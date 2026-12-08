---
name: documentation-standards
description: Mandatory project-wide standards for all documentation, JavaDoc, TSDoc and code comments. Use whenever writing, reviewing or editing any of them anywhere in this repository (Java modules, frontend, docs/, delivery-files/, perf/, scripts, SQL migrations, YAML and other configuration, HTML documents), including when implementing or reviewing code that adds or changes public APIs.
---

# Documentation standards

Documentation in this project is concise, precise, consistent and useful to the
developer reading it. When in doubt, write less.

## Scope

These standards are mandatory for the whole repository: every module, the
`frontend`, `docs/`, `delivery-files/`, `perf/`, scripts, SQL migrations and
configuration files. They cover Markdown and HTML documents, JavaDoc, TSDoc and
comments in any language. The JavaDoc rules apply equally to TSDoc in the
`frontend`. The inline-comment rules apply to comments in TypeScript, SQL, YAML,
shell scripts and Dockerfiles.

## Core principles

1. **Be concise.** Use the fewest words that carry the meaning.
2. **Avoid redundancy.** Do not restate what names, signatures or code already say.
3. **Explain intent.** Say why a component exists, what it is responsible for,
   and which constraints or decisions shape it.
4. **Use precise technical language.** No vague, informal, exaggerated or
   marketing wording ("powerful", "seamless", "robust", "simply").
5. **Prefer simple sentences.** Short sentences, short paragraphs.
6. **Be consistent.** Use the project's terminology (see [Terminology](#terminology)).
7. **Document meaningful behavior.** Contracts, side effects, exceptions,
   concurrency, invariants and non-obvious implementation details come first.
8. **Do not over-document.** Documentation is not a transcript of the code.
9. **Do not invent behavior.** Every statement must be backed by the code, a
   test, an ADR or the requirements in `docs/requirements/`. If unsure, read the
   code or leave it out.
10. **Keep it maintainable.** Describe contracts, not implementation steps that
    will change.

## JavaDoc

### Classes and interfaces

Document a public type when its name alone does not convey its purpose,
responsibility or architectural role.

- State the responsibility in one or two sentences.
- Mention constraints or the architectural role (port, adapter, value object,
  policy) when relevant.
- Do not list methods or fields.

```java
/**
 * Aggregates flight offers from multiple providers into a canonical itinerary.
 */
public class FlightAggregationService {
}
```

### Methods

Document a public method when it has a meaningful contract or non-obvious
behavior. If the name and signature say everything, write no JavaDoc.

- Start with a concise verb phrase in the third person ("Returns…", "Validates…").
- Describe behavior; do not restate the method name.
- Mention side effects, idempotency, thread-safety and business rules when they apply.
- Add `@param`, `@return` and `@throws` only when they add information.

Bad:

```java
/**
 * Gets the flight by its ID.
 *
 * @param id the ID of the flight
 * @return the flight
 */
Flight findById(String id);
```

Better, when the contract needs clarification:

```java
/**
 * Retrieves an itinerary by its identifier.
 *
 * @return the itinerary, or empty if it does not exist
 */
Optional<FlightItinerary> findById(String id);
```

### Parameters and return values

- No trivial descriptions such as "the ID", "the name" or "the result".
- Document constraints, units, currency, time zone, nullability, ranges and
  special values (empty, `null`, sentinel).
- Never add tags only to satisfy a template.

### Exceptions

Document an exception when it is part of the contract: state the condition that
triggers it and the rule it enforces.

```java
/**
 * @throws IllegalArgumentException if {@code amount} is negative or has more
 *         decimal places than the currency allows
 */
```

Do not document generic exceptions without context. Remember the project rule:
invalid business data is reported as `ValidationResult` violations, not
exceptions; document which of the two a method uses when it is not obvious.

### Private members

Do not document private methods or fields unless the logic is non-obvious.

### Records and value objects

Document the invariants enforced in the compact constructor, not the
components that are self-explanatory.

## Inline comments

An inline comment explains one of:

- why a decision was made;
- a non-obvious algorithm;
- a subtle business rule;
- a workaround and its reason;
- a concurrency or consistency constraint.

Never comment on obvious operations.

```java
// Bad
// Increment the counter
counter++;

// Good
// Retry only transient provider failures to avoid repeating invalid requests.
```

Reference the ADR when a comment justifies an architectural decision, e.g.
`// HALF_UP at the final step only (ADR-0003).` Do not leave commented-out
code or `TODO`s without an owner or issue.

## Markdown documentation

Applies to README files, architecture documents, ADRs, guides and any other
Markdown in `docs/`.

### General rules

- Clear, descriptive headings.
- Short paragraphs and concise bullet lists.
- State each fact in one place; link to it elsewhere instead of repeating it.
- Tables only when they improve comparison or readability.
- Code examples only when they clarify usage.
- Write for the intended audience: developers and reviewers of this project.
- No filler introductions, conclusions or transitions.
- Do not explain Java, Spring Boot, Kafka, Redis, PostgreSQL or other
  technologies except where this project's decisions depend on them.
- Record architectural decisions with rationale and consequences.

### README files

Prioritize, in this order where applicable:

1. Purpose.
2. Main capabilities.
3. Technology stack.
4. Prerequisites.
5. Setup and execution.
6. Configuration.
7. API or usage examples.

Avoid theory and background that belongs in architecture documents.

### Architecture documents

Prioritize:

- component responsibilities;
- boundaries and dependencies;
- data flow;
- important design decisions (link the ADR);
- failure handling;
- consistency and reliability constraints.

Do not duplicate implementation-level detail that lives in the code or JavaDoc.

### ADRs

Files live in `docs/adr/` as `NNNN-kebab-case-title.md`. Keep them short and use
this structure:

```markdown
# ADR-NNNN: <decision as a short statement>

- Status: Proposed | Accepted (phase N) | Superseded by ADR-NNNN
- Deviates from: <spec section>        (only if it does)

## Context
## Decision
## Alternatives                        (only if they explain the decision)
## Consequences
```

Consequences list both benefits and costs.

## Language and style

- Write all project documentation, JavaDoc and comments in English.
- Use US spelling consistently.
- Use present tense and active voice ("Returns…", "The adapter retries…").
- Format code identifiers, file paths, properties and commands as `code`.
- Use `{@code …}` and `{@link …}` in JavaDoc rather than HTML tags.
- Avoid first person ("we", "I") in JavaDoc; it is acceptable in ADR rationale.
- No emojis, exclamation marks or rhetorical questions.

## Terminology

Use the terms defined by the domain model and ADRs, and keep them consistent:

- **provider** (not supplier, vendor or GDS, except when naming the mock GDS servers);
- **itinerary**, **offer**, **leg**, **fingerprint** as defined in the domain
  module and ADR-0002;
- **port** and **adapter** for the hexagonal roles;
- **violation** for a business-rule failure reported in a `ValidationResult`.

When introducing a new term, define it once in the relevant ADR or architecture
document and reuse it everywhere else.

## Review checklist

Before finishing documentation work, verify:

- [ ] Every statement is supported by code, tests, ADRs or requirements.
- [ ] No JavaDoc restates the name or signature.
- [ ] `@param`/`@return`/`@throws` appear only where they add information.
- [ ] Side effects, exceptions, concurrency and invariants are documented where relevant.
- [ ] Inline comments explain *why*, not *what*.
- [ ] No information is duplicated across documents.
- [ ] Terminology matches the rest of the project.
- [ ] Text is in English, concise and free of filler.
