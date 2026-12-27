# Verification — SPEC-0126: Run lint in the oms-ui verify commands

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The tool tests ran in the latest `spec verify` (`evidence/spec-tooling-1.log`: 34 tests, 34 passed,
0 skipped; the SPEC-0126 tests are numbers 32 to 34).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | oms-ui's verify commands are `npm test`, `npm run lint` and the gradle check, in `oms-ui/frontend`, pinned by a test | `specs/tools/spec.test.mjs` › "oms-ui's verify runs its tests, lint and the gradle check (SPEC-0126 AC-1)" (exact list and cwd), `evidence/spec-tooling-1.log`. It was red before the config change and green after (tasks.md T-1) | PASS |
| AC-2 | Verify runs lint; its log is in `evidence/`; `last-run.json` lists it with exit code 0 | This ticket's own run: `evidence/last-run.json` lists `npm run lint` for oms-ui with exit code 0; `evidence/oms-ui-2.log` records the cwd `oms-ui/frontend` and "0 errors, 8 warnings" | PASS |
| AC-3 | A lint error makes the lint command exit non-zero, so verify fails | `spec.test.mjs` › "oms-ui lint fails on an error and passes on warnings (SPEC-0126 AC-3, AC-4)": a rules-of-hooks violation through the project's ESLint config exits non-zero and names the rule. "a failing verify command fails verify and is recorded (SPEC-0126 AC-3)": a module whose second command exits 3 makes `spec verify` exit non-zero, with result `fail` and exit codes `[0, 3]` | PASS |
| AC-4 | The current source, with its 8 warnings and no errors, passes lint | the same lint test: a warning-only probe exits 0, and `npm run lint` on the tree exits 0; also `evidence/oms-ui-2.log` (0 errors, 8 warnings, exit 0) | PASS |

## Goal Assessment

The goal: lint errors in oms-ui must be part of the verify evidence. Every oms-ui ticket's
`spec verify` now runs `npm run lint`. An error fails the run, and the output is kept as evidence,
as this ticket's own run shows.
- **Warnings** pass on purpose (proposal).
- **The gradle build and CI** don't run lint, which is out of scope.

**Correction:** the proposal's AC-3 note said an existing tool test already proved that a failing
verify command fails verify. None did, so this ticket added one (design, Context).

**Process:** the implement stage ran with autopilot off, as the approved proposal states, because
the autopilot guard refuses edits to `specs/config.json` and `specs/tools/`. The requester reviews
the diff.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract |
| P-02 | Specification before code, generated models only | PASS | proposal, design and plan before the change |
| P-03 | Never edit generated code | PASS | none touched |
| P-04 | Contracts evolve compatibly | N/A | no contract |
| P-05 | Every state change is recorded in the event log | N/A | no OMS state |
| P-06 | Kafka only through the transactional outbox | N/A | no messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | no database |
| P-08 | Concurrency and idempotency are explicit | N/A | no commands |
| P-09 | Commands and queries stay separate | N/A | no API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no state |
| P-11 | Layering and conventions | PASS | the verify command in `specs/config.json`, as the other modules' are; the tests in the tooling's suite, using its helpers (`repoWith`, `baseConfig`, `NEW_CONFIG`) |
| P-12 | Jackson 3 only | N/A | no Java |
| P-13 | Errors and validation follow the framework specs | N/A | no runtime errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | AC-1 was red then green; AC-3 and AC-4 by tool tests; AC-2 by this ticket's own verify evidence |
| P-15 | Observability | N/A | no runtime flow |
| P-16 | Security | N/A | no runtime or access change |
| P-17 | Simplicity and dependencies | PASS | one config line; no new dependency |
| P-18 | Modules build standalone | PASS | oms-ui's gradle build is unchanged |
| P-19 | Documentation follows behaviour | PASS | `eslint.config.mjs` header, `oms-ui/README.md`, KB `architecture/context/oms-ui.md`; okf-check 0 errors |

## Independent Review

The spec-reviewer agent concluded **MET**: every AC proven, and every policy passes or does not
apply. It found no other doc claiming lint runs on demand only.

Its findings:
1. **[minor] The error probe runs `npx eslint --stdin`, not the `npm run lint` script itself.** A
   changed script, such as `eslint src || true`, would go unnoticed. Fixed: the lint test now also
   asserts `package.json` `scripts.lint === 'eslint src'`. That ties the probes to the verify
   command; the test re-ran green and `spec verify` was re-run afterwards (pass).
2. **[minor] The lint test is skipped where oms-ui has no `node_modules`.** Confirmed: CI's
   `spec-tooling` job (`.github/workflows/build.yml`) runs `node --test` without an npm install
   in oms-ui, so the test is skipped there. The design accepted this; every oms-ui ticket's
   `spec verify` still runs lint. It is recorded under Follow-ups.
3. **[minor] verification.md unfilled.** Expected at review time; resolved by this document.

## Automated Evidence

`evidence/last-run.json`, latest run after the review fix, result **pass**, modules oms-ui, spec-tooling and
oms-knowledge-base.

| Module | Command | Exit code |
|---|---|---|
| oms-ui | `npm test` | 0 |
| oms-ui | `npm run lint` | 0 (0 errors, 8 warnings) |
| oms-ui | `gradlew check` | 0 |
| spec-tooling | `node --test` | 0 (34 tests) |
| oms-knowledge-base | okf-check, its tests, check-kb-refs, docs-check, its tests | 0 each |

The policy check passed.

## Follow-ups

- Optional: install oms-ui's packages in CI's `spec-tooling` job, or run the lint test in the
  oms-ui job, so the SPEC-0126 lint test also runs in CI (review finding 2).

## Verdict

Verdict: GOAL MET
