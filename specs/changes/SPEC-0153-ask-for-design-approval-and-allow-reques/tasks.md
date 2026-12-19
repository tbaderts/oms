# Tasks — SPEC-0153: Ask for design approval and allow requesting changes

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

- [x] **T-1** Add the fixture helpers (`fillDoc`, `awaitingTicket`, `meta`, `ticketText`) and the AC-1 test: the design stage stops for approval with oms's approvals, and approve moves it to plan (AC-1)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0153 AC-1"` in specs/tools passes (it passes without an engine change: the setting is already in specs/config.json since 7abc73b)
- [x] **T-2** Write the failing AC-2 and AC-5 tests, then add `cmdRequestChanges`, its `main` case and its `HELP` line (AC-2, AC-5)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0153 AC-[25]"` in specs/tools passes (both failed with "unknown command" before the engine change)
- [x] **T-3** Write the failing AC-3 test, then add `changesRequested` and `clearChangesRequested`, expose the feedback in `ticketJson`, `nextStep`, `cmdStatus`, `cmdList` and `cmdWait`, and clear it in `cmdAdvance`, `cmdReopen` and `cmdWithdraw` (AC-3)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0153 AC-3"` in specs/tools passes
- [x] **T-4** Write the AC-4 test: a running `spec wait` returns with the stage and the feedback line (AC-4)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0153 AC-4"` in specs/tools passes
- [x] **T-5** Write the failing AC-6 and AC-7 tests, then reserve `request-changes` for humans in `hookPreTool` and let `hookStop` quote `nextStep` (AC-6, AC-7)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0153 AC-[67]"` in specs/tools passes
- [x] **T-6** Write the failing AC-8 test, then update specs/README.md (commands, diagram caption, Human gates and autonomy, a Requesting changes section, hook table) and the spec-design, spec-propose and spec-run skills (AC-8)
  - files: specs/tools/spec.test.mjs, specs/README.md, .claude/skills/spec-design/SKILL.md, .claude/skills/spec-propose/SKILL.md, .claude/skills/spec-run/SKILL.md
  - verify: `node --test --test-name-pattern "SPEC-0153 AC-8"` in specs/tools passes, and so does "the installed skills and reviewer name no OMS paths"
- [x] **T-7** Update the knowledge-base overview: the design gate asks for approval, a stage can be sent back with `spec request-changes`, the hooks reserve it for humans (AC-8)
  - files: oms-knowledge-base/delivery/spec-driven-development.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-8** Write the AC-9 test, then refresh the engine in developer-cockpit and knowledge-server with `spec install` and set `approvals.design: true` in their specs/config.json (AC-9)
  - files: specs/tools/spec.test.mjs, ../developer-cockpit/specs/config.json, ../knowledge-server/specs/config.json, the installed engine files in both repositories
  - verify: `node --test --test-name-pattern "SPEC-0153 AC-9"` in specs/tools passes (it failed before the refresh)
- [x] **T-9** Run the whole engine test suite and the hook registration check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node --test` in specs/tools and `node --test tools/spec-hooks/check-hooks.test.mjs` from the repository root both pass
- [x] **T-10** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0153` exits 0
- [x] **T-11** Fix the independent review's findings: the live-ticket dependency of the adjusted SPEC-0086 AC-1 test, line separators in feedback, the document name of a stage without one, the unconditional save in `cmdAdvance`, the missing tests, the proxy assertions, and the stale `spec-new` skill, `specs/docs` and sibling README texts (AC-1, AC-2, AC-3, AC-8, AC-9)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs, specs/README.md, specs/docs/01-spec-driven-process.md, specs/docs/02-adoption-guide.md, .claude/skills/spec-new/SKILL.md, the engine copies and specs/README.md in both sibling repositories
  - verify: `node --test` in specs/tools passes with 49 tests, and `node --test tools/spec-hooks/check-hooks.test.mjs` passes
- [x] **T-12** Run spec verify again on the final code (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0153` exits 0

## Notes

- T-11 and T-12 were added after the independent review (reopened at implement on 2026-12-18).
- T-1 to T-6 and T-8 edit files under `specs/tools`, which the PreToolUse hook denies while any
  ticket is on autopilot. They run with this ticket's autopilot off (the requester's switch), and
  the ticket is blocked if another session's ticket is on autopilot at that time.
- T-8 writes into the two sibling checkouts. Those changes stay uncommitted there for the requester.
- T-7 is listed under AC-8 as the documentation slice; the knowledge-base page itself is required
  by P-19, not by an acceptance criterion.
