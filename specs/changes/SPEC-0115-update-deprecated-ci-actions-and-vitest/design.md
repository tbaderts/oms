# Design — SPEC-0115: Update deprecated CI actions and vitest config

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `.github/workflows/build.yml` (SPEC-0096) has four jobs: `gradle` (7-module matrix),
  `npm` (oms-ui, mission-control), `node` (oms-knowledge-base, spec-tooling) and `integration`
  (schedule, workflow_dispatch or a pull request labelled `run-integration`). It pins
  `actions/checkout@v4` (4×), `actions/setup-java@v4` (2×), `gradle/actions/setup-gradle@v4` (2×),
  `actions/upload-artifact@v4` (2×) and `actions/setup-node@v4` (2×).
- `.github/workflows/spec-gates.yml` (on `pull_request`) pins `actions/checkout@v4` and
  `actions/setup-node@v4`.
- `.github/workflows/openwiki-update.yml` is out of scope (proposal).
- `specs/tools/ci-workflow.test.mjs` already parses `build.yml` with js-yaml (from
  `tools/okf-check`) and asserts triggers, module coverage, fail-fast and the integration `if`. It is
  the closest example: the new pin check is a sibling test in the same file.
- `mission-control/vitest.config.ts` (vitest 3.2.7 installed, `package.json` pins `"vitest": "3.2.7"`):
  root `test` block with `globals`, `environment: 'node'`,
  `environmentMatchGlobs: [['test/ui/**', 'jsdom']]`, `include: ['test/**/*.test.{ts,tsx}']`,
  `setupFiles: ['test/setup.ts']`, `testTimeout: 20_000`, and the React plugin.
  `npx vitest list` on it prints `DEPRECATED "environmentMatchGlobs" is deprecated. Use
  test.projects …` today. Test folders: `test/ui` (3 `.test.tsx` files), `test/server`, `test/repo`;
  13 test files in all. `npm test` runs vitest twice: everything except
  `test/server/LoadGenerator.test.ts`, then that file alone.
- `test/setup.ts` only stubs `ResizeObserver` when `window` exists, so it is safe in both
  environments.
- Knowledge base: `oms-knowledge-base/delivery/ci-cd.md` describes the jobs and commands but names
  no action versions and no vitest environment setup.

## Approach

Three small edits plus one test, no runtime code.

1. **Workflow pins** (What Changes bullets 1–2). In `build.yml` and `spec-gates.yml` replace:

   | From | To |
   |---|---|
   | `actions/checkout@v4` | `actions/checkout@v7` |
   | `actions/setup-java@v4` | `actions/setup-java@v6` |
   | `actions/setup-node@v4` | `actions/setup-node@v7` |
   | `actions/upload-artifact@v4` | `actions/upload-artifact@v7` |
   | `gradle/actions/setup-gradle@v4` | `gradle/actions/setup-gradle@v5` |

   Inputs stay as they are (`distribution`, `java-version`, `node-version`, `cache`,
   `cache-dependency-path`, `fetch-depth`, `name`, `path`, `if-no-files-found`). Jobs, names,
   triggers and the integration `if` are untouched, so SPEC-0096's existing tests keep passing.

2. **Pin guard** (What Changes bullet 3), in `specs/tools/ci-workflow.test.mjs`:
   - a constant `REQUIRED_PINS = { 'actions/checkout': 'v7', 'actions/setup-java': 'v6',
     'actions/setup-node': 'v7', 'actions/upload-artifact': 'v7', 'gradle/actions/setup-gradle': 'v5' }`
     and `PINNED_WORKFLOWS = ['build.yml', 'spec-gates.yml']`;
   - a pure function `pinViolations(fileName, wf)` that walks `wf.jobs[*].steps[*].uses`, splits
     `owner/repo[/path]@ref`, and for every action named in `REQUIRED_PINS` whose ref differs returns
     `"<file>: <action>@<ref>, expected @<major>"`;
   - test A: both real workflows give `[]`;
   - test B (unhappy path): a copy of the parsed `build.yml` with one step's `uses` set back to
     `actions/setup-java@v4`, and one with `gradle/actions/setup-gradle@v4`, each give exactly one
     violation naming `build.yml` and the action.
   - The existing `workflow()` helper reads only `build.yml`; it gains an optional file name
     argument (default `build.yml`) so existing callers are unchanged.

3. **vitest projects** (What Changes bullet 4). `mission-control/vitest.config.ts` becomes:

   ```ts
   import { defineConfig } from 'vitest/config';
   import react from '@vitejs/plugin-react';

   export default defineConfig({
     plugins: [react()],
     test: {
       globals: true,
       setupFiles: ['test/setup.ts'],
       testTimeout: 20_000,
       projects: [
         {
           extends: true,
           test: { name: 'ui', environment: 'jsdom', include: ['test/ui/**/*.test.{ts,tsx}'] },
         },
         {
           extends: true,
           test: {
             name: 'node',
             environment: 'node',
             include: ['test/server/**/*.test.{ts,tsx}', 'test/repo/**/*.test.{ts,tsx}'],
           },
         },
       ],
     },
   });
   ```

   `extends: true` makes each project inherit the root plugins, globals, setup file and timeout.
   The `package.json` `test` script stays as it is: `--exclude` and a file filter both apply across
   projects, so the LoadGenerator split keeps working (checked in T-verify of AC-7; if it does not,
   the script gains `--project node` on the second run, recorded here as a change).

## Contract Changes

None — no OpenAPI, Avro, HTTP or IPC contract is touched; only CI configuration and a test
configuration change.

## Data & Persistence

None — no tables, migrations or stored files change.

## Events & Messaging

None — no events, topics or outbox messages are involved.

## Domain, State & Orchestration

None — no state machine, task pipeline or validation is involved.

## Alternatives & Decisions

- **setup-gradle major** — v5 (MIT, node24). Rejected v6: its caching is a proprietary component
  under the Gradle Terms of Use; requester decision 2026-12-09. Rejected staying on v4: node20.
- **Pin by major tag** (`@v7`) as today. Rejected SHA pinning: a separate hardening decision with
  its own update process (proposal out of scope).
- **Guard the pins in `ci-workflow.test.mjs`** rather than relying on the annotations alone.
  Annotations only appear after a push; the static test catches a regression locally and in the
  spec-tooling CI job. Rejected a separate test file: the existing file already owns the
  workflow's shape and its YAML loading.
- **vitest `test.projects` with inline projects and `extends: true`.** Rejected
  `test.workspace`/`vitest.workspace.ts` (deprecated in vitest 3.2); rejected per-file
  `// @vitest-environment jsdom` comments (scattered, easy to forget on a new UI test, and the Goal
  names `test.projects`); rejected upgrading vitest (out of scope).
- **The node project lists the UI folder in `exclude`** rather than a narrower include of
  `test/server` and `test/repo`, so a new top-level test folder is still picked up in node, as it
  is today.
- **Changed during implementation (T-4): the node project includes `test/server/**` and
  `test/repo/**` and sets no `exclude`**, because a project's own `exclude` replaces the CLI
  `--exclude` in vitest 3.2.7. With the `exclude` above, `npm test`'s first run also ran
  `LoadGenerator.test.ts` (13 files, 44 tests instead of the baseline's 12 files, 41 tests). The
  cost: a new top-level test folder must be added to one of the two includes; a comment in
  `vitest.config.ts` says so. The `package.json` test script is unchanged.
- No new dependency and no build change (P-17).

## Risks & Mitigations

- **A new action major changes a default** (e.g. checkout credential persistence, setup-node
  caching). Mitigation: release notes for every new major were read in the proposal; none changes
  an input used here. AC-2/AC-4 runs prove the jobs still pass.
- **GitHub-hosted runner too old for node24 actions.** `ubuntu-latest` hosted runners are current;
  no self-hosted runners are used.
- **Projects change what runs where or the file set.** Mitigation: AC-6 compares the
  `vitest list --json` file set against a baseline captured before the change, and checks each
  file's `projectName`.
- **The LoadGenerator split breaks under projects** (filter or exclude applied per project).
  Mitigation: AC-7 runs `npm test` exactly as CI does and compares the passed-test count against
  the baseline.
- **CI evidence needs a push.** Agents never commit or push; see Test Strategy for the handover.

## Test Strategy

Baselines are captured first, before any edit (plan task 1), into
`specs/changes/SPEC-0115-update-deprecated-ci-actions-and-vitest/evidence/`:
`vitest-list-before.json` (`npx vitest list --json=<file>` in mission-control) and
`npm-test-before.txt` (output of `npm run typecheck && npm test`, with its passed-test counts).

**CI evidence (AC-2 to AC-5).** Agents never commit or push. When implementation is done and local
checks pass, the agent stops and asks the orchestrator to commit and push to `main`, and to start a
manual `build` run (workflow_dispatch) on that commit. The agent then reads the results with `curl`
against the public GitHub REST API (`gh` is not installed; a token in `GITHUB_TOKEN` is used only
if the repository is private):
- `GET /repos/{owner}/{repo}/actions/runs?head_sha=<sha>` → the `build` run for `push` and for
  `workflow_dispatch`, with `conclusion`;
- `GET /repos/{owner}/{repo}/actions/runs/{run_id}/jobs` → job names, conclusions and their
  `check_run_url`;
- `GET /repos/{owner}/{repo}/check-runs/{job_id}/annotations` per job → annotation messages,
  searched for `Node.js 20`, `node20` and `deprecated` (case-insensitive).
The run ids, job lists and the annotation search output are saved under `evidence/` and cited in
verification.md.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (spec-tooling, `node --test`) | `specs/tools/ci-workflow.test.mjs` → `test('build and spec-gates pin the current action majors (SPEC-0115 AC-1)')` and `test('an old action pin is reported (SPEC-0115 AC-1)')` | `pinViolations` is `[]` for `build.yml` and `spec-gates.yml`; a parsed copy with `actions/setup-java@v4` or `gradle/actions/setup-gradle@v4` yields one violation naming `build.yml` and the action |
| AC-2 | e2e (CI, read via REST) | push run of `build` on the change commit; evidence `evidence/ci-push-run.json` | run `conclusion: success`; the 11 jobs `oms-contracts`, `oms-kafka-errors`, `oms-core`, `oms-streaming-service`, `oms-exchange-simulator`, `oms-price-service`, `oms-ui`, `oms-ui (npm)`, `mission-control (npm)`, `oms-knowledge-base`, `spec-tooling` each `success`; `oms-core integration tests` `skipped` |
| AC-3 | e2e (CI, read via REST) | annotations of every job of the AC-2 run; evidence `evidence/ci-push-annotations.txt` | no annotation message matches `/node\.?js 20|node20|deprecated/i` |
| AC-4 | e2e (CI, read via REST) | workflow_dispatch run of `build` started by the orchestrator; evidence `evidence/ci-dispatch-run.json` and `evidence/ci-dispatch-annotations.txt` | job `oms-core integration tests` is `success`; no annotation on it matches the AC-3 pattern |
| AC-5 | e2e (CI) if a pull request exists, otherwise unit | `spec-gates` run on a pull request, read via REST; fallback `ci-workflow.test.mjs` pin test on `spec-gates.yml` (AC-1) | run succeeds with no matching annotation; or, with no pull request, the static pin check on `spec-gates.yml` passes. verification.md names which evidence was used (the single-maintainer workflow opens no pull requests, so the fallback is expected) |
| AC-6 | integration (mission-control tooling) | command check: `npx vitest list --json=evidence/vitest-list-after.json` in mission-control, compared by a one-off node snippet recorded in tasks.md against `evidence/vitest-list-before.json` | same set of test files; every `test/ui/**` entry has `projectName: 'ui'`, every other `projectName: 'node'`; `vitest.config.ts` maps `ui`→`jsdom` and `node`→`node`. The 3 UI component tests render React into the DOM and fail outside jsdom, so AC-7 passing also proves their environment |
| AC-7 | integration (mission-control verify) | `npm run typecheck && npm test` in mission-control (CI's command and `specs/config.json` verify), output saved as `evidence/npm-test-after.txt` | exit 0; passed-test count of each of the two vitest runs equals `npm-test-before.txt`; output has no `environmentMatchGlobs` and no `DEPRECATED` (the before output has the warning, showing the check can see it) |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is added or changed |
| P-02 | Specification before code, generated models only | n/a | No API or model is involved; the proposal is the spec for the CI change |
| P-03 | Never edit generated code | n/a | No generated code is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No order state is involved |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka publishing |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No concurrent or replayed processing is introduced |
| P-09 | Commands and queries stay separate | n/a | No command or query API is involved |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transition is involved |
| P-11 | Layering and conventions | comply | The pin check follows the existing structure of `ci-workflow.test.mjs` (js-yaml loader, `node:test`); the vitest config stays in its file |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No request validation or error responses |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | AC-1 tests are written and seen to fail on the current `@v4` pins before the workflows change; baselines for AC-6/AC-7 are captured before the config edit; AC-2–AC-5 are proven by CI runs read through the REST API |
| P-15 | Observability | n/a | No runtime behaviour changes; CI annotations are the observable here and are covered by AC-3/AC-4 |
| P-16 | Security | comply | Workflow `permissions: contents: read` unchanged; only first-party `actions/*` and `gradle/actions` majors change; v5 avoids taking on new licence terms; no secrets are added; any `GITHUB_TOKEN` used for curl is read from the environment and never written to evidence |
| P-17 | Simplicity and dependencies | comply | No new dependency; one config file rewritten in place, two workflow files edited, one test file extended |
| P-18 | Modules build standalone | comply | mission-control's `npm test` and `npm run typecheck` stay self-contained; the Gradle jobs and their commands are unchanged |
| P-19 | Documentation follows behaviour | comply | `delivery/ci-cd.md` names no action versions; one sentence is added there on mission-control's two vitest projects (see below) |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/ci-cd.md`: in the npm job description, note that mission-control's
  Vitest run has two projects, `ui` (jsdom, `test/ui/**`) and `node` (`test/server/**`,
  `test/repo/**`), and that `ci-workflow.test.mjs` guards the action majors. No action
  versions are added to the page, so it does not go stale at the next bump.
