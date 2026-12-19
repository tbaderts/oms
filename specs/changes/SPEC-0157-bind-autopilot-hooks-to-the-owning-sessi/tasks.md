# Tasks — SPEC-0157: Bind autopilot hooks to the owning session

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Add the test helpers (`asSession`, `stopAs`, `editAs`, `owner`, the session ids A and B) and the failing AC-1 and AC-6 tests; then add `autopilotFile`, `autopilotState`, `ownerSession`, `shortSession` and `findTickets`, write the claim in `hookPreTool`, bind it in `cmdAutopilot`, and show the owner in `ticketJson` and `cmdStatus` (AC-1, AC-6)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0157 AC-1\)"` in specs/tools passes (it failed before the engine change), and the `status` and `owner` assertions of "SPEC-0157 AC-6" pass
- [x] **T-2** Write the failing AC-3 and AC-5 tests and the AC-2 test, then add `holds` and let `hookStop` pick only a ticket that holds the stopping session, reading its state through `autopilotState` (AC-2, AC-3, AC-5, AC-6)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0157 AC-[2356]\)"` in specs/tools passes (AC-3 and AC-5 failed before the engine change)
- [x] **T-3** Write the failing AC-4 test and the AC-9, AC-10 and AC-11 tests, then filter `earlyTickets` in `hookPreTool` with `holds` (AC-4, AC-9, AC-10, AC-11)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0157 AC-(4|9|10|11)\)"` in specs/tools passes (AC-4 failed before the engine change)
- [x] **T-4** Write the AC-7 and AC-8 tests (take over, a repeated `on` without a claim, `off`, `done`) and the two extra cases from the design (a claim for an unknown ticket, a denied command leaves no claim); fix what they show (AC-7, AC-8)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0157"` in specs/tools passes for AC-1 to AC-11
- [x] **T-5** Adjust `oms config keeps SPEC ids and an unchanged list (SPEC-0086 AC-1)` for the additive `autopilotSession` field (AC-12)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0086 AC-1"` in specs/tools passes
- [x] **T-6** Write the failing documentation half of the AC-12 test, then update specs/README.md (hooks table, a paragraph on which session a ticket holds, the `autopilot` command line) and the spec-run skill (AC-12)
  - files: specs/tools/spec.test.mjs, specs/README.md, .claude/skills/spec-run/SKILL.md
  - verify: `node --test --test-name-pattern "README, skill and knowledge base describe the owning session"` fails only on the knowledge-base page, and "the installed skills and reviewer name no OMS paths" passes
- [x] **T-7** Update the knowledge-base overview: the hooks act on the owning session, how a session takes a ticket over, what a ticket without an owner does (AC-12)
  - files: oms-knowledge-base/delivery/spec-driven-development.md
  - verify: `node --test --test-name-pattern "README, skill and knowledge base describe the owning session"` in specs/tools passes, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-8** Write the sibling half of the AC-12 test, then refresh the engine and the skill in developer-cockpit and knowledge-server with `spec install` and copy specs/README.md to both (AC-12)
  - files: specs/tools/spec.test.mjs, the installed engine files and specs/README.md in ../developer-cockpit and ../knowledge-server
  - verify: `node --test --test-name-pattern "has the session-aware engine"` in specs/tools passes (it failed before the refresh), and `node specs/tools/spec.mjs install ../developer-cockpit --check` and `… ../knowledge-server --check` exit 0
- [x] **T-9** Run the whole engine test suite and the hook registration check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11, AC-12)
  - files: none
  - verify: `node --test` in specs/tools and `node --test tools/spec-hooks/check-hooks.test.mjs` from the repository root both pass
- [x] **T-10** Check the real hook input of this session and of a subagent: run a command whose text matches the claim pattern for this ticket, once from this session and once from a subagent, and read the claim each leaves in the ticket's `.autopilot.json` (AC-9)
  - files: none (the result is recorded in verification.md)
  - verify: both claims are the same `session_id`, and it is the id of this session's transcript; if they differ, `spec reopen SPEC-0157 design` with the finding
- [x] **T-11** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11, AC-12)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0157` exits 0
- [x] **T-12** Fix the independent review's engine findings, test first: a claim expires (2 minutes), so quoted command text or a command that never ran cannot bind a session later; the Stop hook takes the progress fingerprint before it re-reads the state and writes nothing when the ticket was taken over meanwhile; a session is held by a ticket it owns before a ticket without an owner; edits to a ticket's `.autopilot.json` are denied (AC-1, AC-5, AC-6, AC-7)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0157"` in specs/tools passes, including the new tests "a claim expires", "a session is held by its own ticket before one without an owner" and "the hook state file cannot be edited" (each failed before the engine change)
- [x] **T-13** Add the tests the review asked for on behaviour that already holds: release on withdraw and archive, the owner restored by a reopen from done, a blocked or awaiting ticket that keeps its owner (AC-8)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0157 AC-8"` in specs/tools passes
- [x] **T-14** Correct the documentation the review found imprecise: the hooks table in specs/docs/01-spec-driven-process.md, which rules the spec-run skill says are bound to the session, the check that `spec status` names this session, and that a reopened ticket holds its session again; ignore `.autopilot.json` in both sibling repositories and refresh their engine (AC-12)
  - files: specs/docs/01-spec-driven-process.md, .claude/skills/spec-run/SKILL.md, specs/README.md, specs/tools/spec.test.mjs, .gitignore, specs/README.md and the installed engine files in ../developer-cockpit and ../knowledge-server
  - verify: `node --test --test-name-pattern "SPEC-0157 AC-12"` in specs/tools passes, and `git check-ignore -q specs/changes/X-1-a/.autopilot.json` exits 0 in both sibling repositories
- [x] **T-15** Run the whole engine test suite, the hook registration check and spec verify on the final code (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11, AC-12)
  - files: none
  - verify: `node --test tools/spec-hooks/check-hooks.test.mjs` passes and `node specs/tools/spec.mjs verify SPEC-0157` exits 0

## Notes

- T-12 to T-15 were added after the independent review (reopened at implement on 2026-12-18).
  T-12 changes one decision of the approved design, "no time limit on a claim"; design.md records
  the change under Alternatives & Decisions.

- T-1 to T-6 and T-8 edit files under `specs/tools`, which the PreToolUse hook denies while any
  ticket is on autopilot. They run with this ticket's autopilot off (the requester's switch), and
  the ticket is blocked if another session's ticket is on autopilot at that time.
- The working tree still holds the uncommitted changes of SPEC-0153 in the same files
  (`spec.mjs`, `spec.test.mjs`, the README, the `spec-run` skill). This ticket builds on them.
- T-8 writes into the two sibling checkouts. Those changes stay uncommitted there for the requester.
- T-10 uses a subagent. If none may be started before the verify stage, it runs with the
  spec-reviewer there, before the review itself.
- T-7 is listed under AC-12 as the documentation slice; the knowledge-base page is also required
  by P-19.
