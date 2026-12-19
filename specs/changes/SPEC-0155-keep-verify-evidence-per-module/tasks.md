# Tasks — SPEC-0155: Keep verify evidence per module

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

- [x] **T-1** Add the SPEC-0155 test group's helpers: a temporary repository with modules A, B (and C) whose verify commands are a small Node script recording `start`/`end` markers with timestamps into `tmp/runs.log`, able to sleep, to fail while a flag file exists and to wait for a release file; helpers to read the markers, change a module file and set config keys (AC-1, AC-6, AC-7)
  - files: specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0155"` in specs/tools runs the group's first test (a full verify in the helper repo writes both modules' markers) and it passes
- [x] **T-2** Write the failing tests for per-module evidence and selective re-runs, then implement `planVerify`, `moduleRuns` in `last-run.json`, reused entries in `commands[]`, the reused console line and `--all` (still running modules one at a time); update the SPEC-0154 AC-4 key assertion to the new key set (AC-1, AC-2, AC-3, AC-4)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0155 AC-[1234]|SPEC-0154"` in specs/tools passes; the new tests failed before the change
- [x] **T-3** Write the failing tests for per-module freshness and legacy evidence, then implement `evidenceFreshness` and use it in `GATES.verify` (stale modules named), `statusJson` (`staleModules`, `moduleRuns`) and the status text (AC-5, AC-8)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0155 AC-[58]"` in specs/tools passes, with the legacy file written by the HEAD engine
- [x] **T-4** Write the failing concurrency tests, then make `cmdVerify` async with a module scheduler: `spawn`, `verify.concurrency` (default 2, values below 1 count as 1), `modules.<m>.lock`, producers before consumers, per-line console output with failure tails (AC-6)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0155 AC-6"` in specs/tools passes: overlap for independent modules at limit 2, none for a shared lock, a consumer or limit 1
- [x] **T-5** Write the failing progress test, then add `running` and `reusedModules` to `progress.json` and `verifyProgress`, and list every running command in `verifyLine` (one running command keeps today's line) (AC-7)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0155 AC-7|SPEC-0154"` in specs/tools passes
- [x] **T-6** Configure oms: `"verify": { "concurrency": 2 }` and `"lock": "gradle"` on oms-contracts, oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service and oms-ui (AC-6)
  - files: specs/config.json
  - verify: `node -e` reading specs/config.json shows the seven locked modules and concurrency 2, and `node specs/tools/spec.mjs status SPEC-0155` still runs
- [x] **T-7** Document re-running a verification: README passage (reuse, `--all`, stale modules, `verify.concurrency`, `lock`), spec-verify skill note on re-runs and `--all`, KB delivery page sentence; add the AC-9 doc test first (AC-9)
  - files: specs/README.md, .claude/skills/spec-verify/SKILL.md, oms-knowledge-base/delivery/spec-driven-development.md, specs/tools/spec.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0155 AC-9"` in specs/tools passes; `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-8** Install the engine and README into both siblings (AC-9)
  - files: ../developer-cockpit (installed engine, skills, specs/README.md), ../knowledge-server (same)
  - verify: `node specs/tools/spec.mjs install ../developer-cockpit --check` and `… ../knowledge-server --check` exit 0, and the sibling tests in specs/tools pass
- [x] **T-9** Run the whole engine suite and the hook check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node --test` in specs/tools and `node --test tools/spec-hooks/check-hooks.test.mjs` pass
- [x] **T-10** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0155` exits 0

- [x] **T-11** Fix the independent review's blocking findings, test first: the scheduler starts any ready module before falling back (the fallback only for a true cycle), so a consumer listed first in the ticket still waits for its producer; an exception in a module's run fails that module, and every planned command that did not end is recorded with `exitCode: null` (AC-6, AC-3)
  - files: specs/tools/spec.test.mjs, specs/tools/spec.mjs
  - verify: `node --test --test-name-pattern "SPEC-0155"` in specs/tools passes, including the new consumer-listed-first case of AC-6 and the throwing-module case (both failed before the fix)
- [x] **T-12** Fix the minor findings: take each re-run module's fingerprint when its own commands end; reuse a module only when its earlier command entries match its recorded commands; correct the README on what a re-run covers and on waiting for producers (AC-1, AC-9)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs, specs/README.md, the siblings' installed engine and README
  - verify: `node --test --test-name-pattern "SPEC-0155"` in specs/tools passes, and both `install --check` exit 0
- [x] **T-13** Run the whole engine suite, the hook check and spec verify again on the final code (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node --test` in specs/tools and `node --test tools/spec-hooks/check-hooks.test.mjs` pass, and `node specs/tools/spec.mjs verify SPEC-0155 --all` exits 0

## Notes

- T-11 to T-13 were added after the independent review's first round (reopened at implement on
  2026-12-19).

- T-2 to T-7 edit files under `specs/tools` and `specs/config.json`, which the PreToolUse hook
  denies while any ticket is on autopilot. They run with this ticket's autopilot off (asked of the
  requester first), as for SPEC-0153, SPEC-0154 and SPEC-0157.
- T-2 keeps modules running one at a time; T-4 then changes only the scheduling, so the reuse
  tests stay valid across the switch to `spawn`.
