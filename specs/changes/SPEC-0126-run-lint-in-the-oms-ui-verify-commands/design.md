# Design — SPEC-0126: Run lint in the oms-ui verify commands

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**What verify runs.** `specs/config.json` → `modules['oms-ui']` is
`{ "cwd": "oms-ui/frontend", "verify": ["npm test", "..\\gradlew.bat -p .. check"] }`.
`spec verify` (`specs/tools/spec.mjs`, the verify command) runs each command of each module with
`spawnSync(cmd, { cwd, shell: true })`. It writes one log per command to `evidence/<module>-<n>.log`
and records `{module, command, exitCode, seconds, log}` in `evidence/last-run.json`. Every command
runs even after one fails, and the run's result is `fail` when any exit code is non-zero.

**Lint.** `oms-ui/frontend/package.json` defines `"lint": "eslint src"`. `eslint.config.mjs`
(SPEC-0110) sets `react-hooks/rules-of-hooks` to `error` and `react-hooks/exhaustive-deps` to
`warn`. ESLint exits 1 on an error and 0 on warnings alone. The current tree has 0 errors and 8
warnings, and `npm run lint` exits 0.

**The places that say lint is run on demand only:**
- the header comment of `eslint.config.mjs` ("it is not part of build, test, the spec verify command
  or CI");
- `oms-ui/README.md` ("`npm run lint` | ESLint hook rules, on demand");
- `oms-knowledge-base/architecture/context/oms-ui.md` ("`npm run lint` … runs on demand only").

**Tests of the spec tooling.** `specs/tools/spec.test.mjs` is run with `node --test`; it is module
`spec-tooling`'s verify command.
- `repoWith({engine, config})` builds a throw-away git repository with the engine and a config.
- `NEW_CONFIG()` reads the real `specs/config.json`.
- Existing tests already pin other repositories' verify commands (`siblingRepoChecks`).
- No test proves that a failing verify command fails `spec verify`, so the proposal's AC-3 note
  that an existing test covers it was wrong. This design adds that test.

**The autopilot guard.** `hookPreToolUse` refuses edits to `specs/config.json`,
`specs/(policies|tools|templates)/` while any ticket is on autopilot. So the implement stage runs
with autopilot off (proposal, resolved question 3).

## Approach

1. **`specs/config.json`.** oms-ui's verify becomes
   `["npm test", "npm run lint", "..\\gradlew.bat -p .. check"]`.
   - Lint comes second, after the tests and before the slow build. Every command runs anyway, so the
     order only decides the order of the logs.
2. **`specs/tools/spec.test.mjs`** gains three tests:
   - **"oms-ui's verify runs its tests, lint and the gradle check (SPEC-0126 AC-1)".** It parses
     `NEW_CONFIG()` and asserts oms-ui's `cwd` and its exact `verify` list.
   - **"a failing verify command fails verify and is recorded (SPEC-0126 AC-3)".**
     - It uses `repoWith` with a module `app` whose verify is
       `['node -e "process.exit(0)"', 'node -e "process.exit(3)"']`. It commits, then creates a
       ticket for `app`.
     - It asserts that `spec verify` exits non-zero, that `last-run.json` has result `fail` and exit
       codes `[0, 3]`, and that both logs exist.
     - This pins existing engine behaviour that nothing tested.
   - **"oms-ui lint fails on an error and passes on warnings (SPEC-0126 AC-3, AC-4)".**
     - It is skipped when `oms-ui/frontend/node_modules` is missing, as the sibling checks skip a
       missing checkout.
     - It runs ESLint with the project's config over stdin, so no file is written into oms-ui:
       `npx eslint --stdin --stdin-filename src/__lintProbe.tsx` in `oms-ui/frontend`, with
       `shell: true` for Windows.
     - A component calling a hook inside a condition (`rules-of-hooks`, error) exits 1.
     - A `useEffect` with a missing dependency (`exhaustive-deps`, warning only) exits 0.
     - `npm run lint` on the real tree exits 0 (AC-4).
3. **Wording.** The three "on demand only" places say lint is also part of oms-ui's `spec verify`
   (SPEC-0126). Lint stays out of the gradle build and CI.

| What Changes (proposal) | Where |
|---|---|
| oms-ui verify gains `npm run lint` | `specs/config.json` |
| A lint error fails verify; its log is evidence | the engine as it is, proven by the new tool tests and the ticket's own verify run |
| Docs say lint is part of verify | `eslint.config.mjs` comment, `oms-ui/README.md`, KB `architecture/context/oms-ui.md` |

## Contract Changes

None. No OpenAPI or Avro file changes, and no API changes.

## Data & Persistence

None.

## Events & Messaging

None.

## Domain, State & Orchestration

None. This is a build and process change only.

## Alternatives & Decisions

- **Lint as a verify command, not a gradle `check` dependency.**
  - *Rejected:* an `npmLint` task wired into `oms-ui/build.gradle` `check`. That would also put lint
    in every gradle build and in CI, which is out of scope (proposal) and slows the build for
    everyone.
  - *Chosen:* the verify command is the smallest change that puts lint into the ticket evidence.
- **Warnings don't fail.** `eslint src` without `--max-warnings 0` (proposal, resolved question
  1). The 8 existing `exhaustive-deps` warnings stay allowed.
- **Prove "lint fails on an error" with ESLint on stdin, using the project's config.**
  - *Rejected:* writing a bad file into `oms-ui/frontend/src` during a test. A crash or a parallel
    run could leave it behind, and it would race with other sessions working in the tree.
- **The new tests go in `spec.test.mjs`, the tooling's suite.** No new test runner.
- **Dependencies:** none new. ESLint is already a dev dependency (SPEC-0110).

## Risks & Mitigations

- **The lint test needs `oms-ui/frontend/node_modules`.** It is skipped when missing, and says why.
  oms-ui's own verify, `npm run lint`, still proves lint for any oms-ui ticket.
- **`npx` on Windows** needs a shell. The test uses `shell: true`, as the engine does.
- **Verify takes longer** by the lint run, about 10 s.
- **A lint error already in the tree would fail every later oms-ui verify.** There are 0 today, and
  the ticket's own verify run proves it.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (node --test) | `specs/tools/spec.test.mjs` › "oms-ui's verify runs its tests, lint and the gradle check (SPEC-0126 AC-1)" | oms-ui `cwd` is `oms-ui/frontend`; `verify` equals `["npm test", "npm run lint", "..\\gradlew.bat -p .. check"]` |
| AC-2 | evidence of this ticket's own `spec verify` | `evidence/last-run.json` and `evidence/oms-ui-2.log` | the command `npm run lint`, exit code 0, its log present |
| AC-3 | unit (node --test) | `spec.test.mjs` › "a failing verify command fails verify and is recorded (SPEC-0126 AC-3)"; "oms-ui lint fails on an error and passes on warnings (SPEC-0126 AC-3, AC-4)" | verify exits non-zero with result `fail` and exit codes `[0, 3]`; ESLint over a rules-of-hooks violation exits 1 |
| AC-4 | unit (node --test) | the same lint test | ESLint over an exhaustive-deps-only probe exits 0; `npm run lint` on the tree exits 0 |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract |
| P-02 | Specification before code, generated models only | comply | proposal and design first; no models |
| P-03 | Never edit generated code | comply | none touched |
| P-04 | Contracts evolve compatibly | n/a | no contract |
| P-05 | Every state change is recorded in the event log | n/a | no OMS state |
| P-06 | Kafka only through the transactional outbox | n/a | no messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database |
| P-08 | Concurrency and idempotency are explicit | n/a | no commands |
| P-09 | Commands and queries stay separate | n/a | no API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no state |
| P-11 | Layering and conventions | comply | module verify commands live in `specs/config.json`, tooling tests in `spec.test.mjs`, as for the other modules |
| P-12 | Jackson 3 only | n/a | no Java |
| P-13 | Errors and validation follow the framework specs | n/a | no runtime errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | AC-1, AC-3 and AC-4 by the tool tests, written before the config change; AC-2 by the ticket's own verify evidence |
| P-15 | Observability | n/a | no runtime flow |
| P-16 | Security | n/a | no runtime or access change |
| P-17 | Simplicity and dependencies | comply | one config line; no new dependency; no gradle wiring |
| P-18 | Modules build standalone | comply | oms-ui's build is unchanged; lint runs in its own folder |
| P-19 | Documentation follows behaviour | comply | eslint config comment, oms-ui README, KB `architecture/context/oms-ui.md` |

## Knowledge Base Updates

- `architecture/context/oms-ui.md`: `npm run lint` runs on demand and as part of oms-ui's
  `spec verify` (SPEC-0126), not in the gradle build or CI.
