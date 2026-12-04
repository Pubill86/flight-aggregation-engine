# Quorum Log

Append-only record of quorum decisions (see `docs/process/quorum-protocol.md`).

| # | Date | Decision | Panel | Votes | Outcome | Notes |
|---|------|----------|-------|-------|---------|-------|
| 1 | 2026-12-03 | D3 Phase 1 – domain module (round 1) | software-architect, code-reviewer, qa-engineer | 3 × APPROVE_WITH_CONDITIONS | Conditions pending | 0 CRITICAL/HIGH. Reviewer: 4 MEDIUM (id ordering untested, rates not snapshotted, in-batch re-quotes, offset-dependent date). Architect: 3 doc conditions. QA: no wall-clock test, DEPARTED +1s boundary, golden hash, phase-2 backlog. |
| 2 | 2026-12-03 | D3 Phase 1 – domain module (delta re-vote) | code-reviewer verified all 14 conditions | APPROVE | **APPROVED (3/3)** | Evidence: `mvn -B verify` 195 tests / 0 failures; JaCoCo 97.1% instr / 96.3% branch. New LOW N1 fixed; N2 accepted (non-positive rate is an infrastructure bug, fail-fast intended). |
| 3 | 2026-12-03 | D1 deviations from spec (ADR-0001..0004, 0006) | software-architect, code-reviewer | APPROVE | Accepted | ADR-0005 stays **Proposed** until its open issues are resolved at the start of phase 3. |
