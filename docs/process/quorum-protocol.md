# Quorum Protocol for the Agent Team

Every non-trivial change in this repository is decided by a **quorum** of the
project subagents defined in `.claude/agents/`, not by any single agent. This
document is the single source of truth for how that works. All agents must
follow it.

## 1. Roles

| Agent                  | Kind          | Owns                                                            |
|------------------------|---------------|-----------------------------------------------------------------|
| `software-architect`   | Design        | Architecture, ADRs, ports/contracts, module boundaries          |
| `backend-engineer`     | Implementation| `domain`, `application`, REST interface layer                   |
| `integration-engineer` | Implementation| Provider adapters, Kafka, Redis, Resilience4j                   |
| `data-engineer`        | Implementation| PostgreSQL schema, Flyway, persistence adapters, query tuning   |
| `frontend-engineer`    | Implementation| `frontend/`                                                     |
| `devops-engineer`      | Implementation| Dockerfiles, `docker-compose.yml`, `deploy/`, observability     |
| `qa-engineer`          | Review + Test | Test strategy, integration/contract/perf tests, coverage gaps   |
| `code-reviewer`        | Review (R/O)  | Independent review; never edits files                           |

## 2. Decision types and who votes

| Decision type                                | Voting panel (author never votes on own work)                     | Approval rule |
|----------------------------------------------|-------------------------------------------------------------------|---------------|
| **D1 – Architecture / ADR**                  | architect, code-reviewer, owner of the most affected area         | 3 of 3        |
| **D2 – Contract change** (domain model, port interfaces, REST API, provider contract, DB schema, Kafka event schema) | architect, code-reviewer, qa-engineer, + every implementation owner that consumes the contract | ≥ 2/3 of panel, architect must approve |
| **D3 – Phase gate** (a phase is "done")      | architect, code-reviewer, qa-engineer                             | 3 of 3        |
| **D4 – Ordinary implementation change**      | code-reviewer + one other non-author agent                        | 2 of 2        |
| **D5 – Disputed finding**                    | architect, code-reviewer, qa-engineer                             | simple majority (2 of 3) |

## 3. Vetoes

Approval is blocked, regardless of vote count, while any of these is open:

- A **CRITICAL** or **HIGH** finding from `code-reviewer` (can be overturned only
  through a D5 vote with written evidence).
- A dependency-direction violation flagged by `software-architect`
  (`domain` → anything external is never allowed).
- A failing or skipped test reported by `qa-engineer` for the code under review.

## 4. Vote format

Each voter returns exactly this block (in its final report), so votes can be
tallied mechanically and appended to `docs/decisions/quorum-log.md`:

```
QUORUM-VOTE
decision: <D1..D5> <short title>
voter: <agent name>
vote: APPROVE | APPROVE_WITH_CONDITIONS | REJECT
evidence: <files/lines read, tests run and their result>
conditions: <only for APPROVE_WITH_CONDITIONS; each must be verifiable>
findings: <CRITICAL/HIGH/MEDIUM/LOW list, or "none">
```

`APPROVE_WITH_CONDITIONS` counts as an approval only once every condition is
verified as met by a second agent.

A vote without evidence is invalid.

## 5. Procedure

1. **Propose** – the author (or the orchestrating session) writes the proposal:
   what changes, which contracts are touched, how it was tested.
2. **Review in parallel** – each panel member reviews independently and returns a
   `QUORUM-VOTE`. Reviewers do not see each other's votes before voting.
3. **Tally** – the orchestrator records the votes in `docs/decisions/quorum-log.md`.
4. **Resolve** – findings are fixed by the owning implementation agent; the
   affected voters re-vote on the delta only.
5. **Deadlock** – after two rounds without quorum the decision escalates to the
   human owner of the repository, with both positions summarized.

## 6. Ownership and coordination

An agent must not modify files outside its owned area without a D4 approval from
the owner of that area. Shared files (`pom.xml`, `CLAUDE.md`, this document) are
changed only through D2 (or D1 for this document).
