# Design — SPEC-0096: Build and test every module on push

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Workflows today.**
  - `.github/workflows/spec-gates.yml` runs on `pull_request` only: Node 22, then
    `node specs/tools/spec.mjs ci`.
  - `openwiki-update.yml` runs daily and has been failing.
  - Both use `actions/checkout@v4` and `actions/setup-node@v4`. This is the closest example, and the
    new workflow follows its style.
- **The builds.** The repository is a Gradle composite (`settings.gradle`). Each module is an
  independent build with its own `gradlew` that includes `../oms-contracts`. Each uses Java 25
  through `java.toolchain.languageVersion`, and none configures toolchain auto-provisioning, so the
  runner must provide JDK 25.
  - Root `buildAll` = every build's `assemble` + `test`; `checkAll` = every build's `check`
    (SPEC-0091).
  - In oms-core, `test` excludes `@Tag("integration")`, `integrationTest` runs only those, and
    `check` depends on both.
  - oms-streaming-service and oms-exchange-simulator use Testcontainers inside their ordinary
    `test`, so they need Docker even for the push run. GitHub's `ubuntu-latest` has Docker.
  - oms-ui's Gradle build downloads Node 22.20.0 (gradle-node-plugin), runs `npm install` and the
    React build, and copies it into the jar.
  - `oms-price-service/gradlew` is mode 100644 in the index; the other five are 100755.
- **Module verify commands** (`specs/config.json` → `modules`):
  - the five Gradle services and oms-contracts run `./gradlew check`;
  - oms-ui runs `npm test -- --watchAll=false --passWithNoTests` in `oms-ui/frontend`, then the
    Gradle check;
  - mission-control runs `npm run typecheck`, then `npm test`;
  - spec-tooling runs `node --test` in `specs/tools`;
  - oms-knowledge-base has `verify: []`; its check is okf-check (TD-14).
- **Lock files**: `oms-ui/frontend`, `mission-control` and `tools/okf-check` each have a
  `package-lock.json`.
- **spec-tooling tests.** `specs/tools/spec.test.mjs` uses `node:test` and `node:assert/strict`. It
  skips the sibling-repository tests when those repositories are not checked out, so it runs on a
  bare runner. `node --test` in `specs/tools` picks up every `*.test.mjs` there.
  `spec install` copies only `spec.mjs` and `settings-hooks.json` from `specs/tools`, so a new test
  file there stays OMS-only.
- **YAML.** No YAML parser is available to `specs/tools`. `tools/okf-check` already depends on
  `js-yaml` (^4.1.0, in its lock file).
- **GitHub API.** The repository `tbaderts/oms` is public. Runs and jobs, including step names and
  conclusions, can be read without credentials. Job logs cannot.

## Approach

### 1. The workflow: `.github/workflows/build.yml`

```yaml
name: build

# Builds and tests every module (SPEC-0096). Unit tests on every push to main; oms-core's
# integration tests nightly, on a manual run, or on a pull request labelled run-integration.
on:
  push:
    branches: [main]
  pull_request:
    types: [opened, synchronize, reopened, labeled]
  schedule:
    - cron: "0 2 * * *"
  workflow_dispatch:

permissions:
  contents: read

jobs:
  gradle:
    name: ${{ matrix.module }}
    runs-on: ubuntu-latest
    strategy:
      fail-fast: false
      matrix:
        include:
          - { module: oms-contracts,          tasks: "assemble check" }
          - { module: oms-core,               tasks: "assemble test" }
          - { module: oms-streaming-service,  tasks: "assemble check" }
          - { module: oms-exchange-simulator, tasks: "assemble check" }
          - { module: oms-price-service,      tasks: "assemble check" }
          - { module: oms-ui,                 tasks: "assemble check" }
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: "25" }
      - uses: gradle/actions/setup-gradle@v4
      - name: Build and test
        working-directory: ${{ matrix.module }}
        run: ./gradlew ${{ matrix.tasks }} --no-daemon
      - name: Upload test reports
        if: failure()
        uses: actions/upload-artifact@v4
        with:
          name: test-reports-${{ matrix.module }}
          path: ${{ matrix.module }}/build/reports/tests/
          if-no-files-found: ignore

  npm:
    name: ${{ matrix.module }} (npm)
    runs-on: ubuntu-latest
    strategy:
      fail-fast: false
      matrix:
        include:
          - { module: oms-ui,          dir: oms-ui/frontend, run: "npm test -- --watchAll=false --passWithNoTests" }
          - { module: mission-control, dir: mission-control, run: "npm run typecheck && npm test" }
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-node@v4
        with:
          node-version: 22
          cache: npm
          cache-dependency-path: ${{ matrix.dir }}/package-lock.json
      - name: Install
        working-directory: ${{ matrix.dir }}
        run: npm ci
      - name: Test
        working-directory: ${{ matrix.dir }}
        env: { CI: "true" }
        run: ${{ matrix.run }}

  node:
    name: ${{ matrix.module }}
    runs-on: ubuntu-latest
    strategy:
      fail-fast: false
      matrix:
        include:
          - { module: oms-knowledge-base, run: "node tools/okf-check/okf-check.mjs oms-knowledge-base" }
          - { module: spec-tooling,       run: "cd specs/tools && node --test" }
    steps:
      - uses: actions/checkout@v4
        with: { fetch-depth: 0 }   # okf-check dates drift warnings from git history
      - uses: actions/setup-node@v4
        with: { node-version: 22 }
      - name: Install okf-check
        run: npm ci --prefix tools/okf-check
      - name: Check
        run: ${{ matrix.run }}

  integration:
    name: oms-core integration tests
    if: >-
      github.event_name == 'schedule' ||
      github.event_name == 'workflow_dispatch' ||
      (github.event_name == 'pull_request' &&
       contains(github.event.pull_request.labels.*.name, 'run-integration'))
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: "25" }
      - uses: gradle/actions/setup-gradle@v4
      - name: Integration tests (oms-core integrationTest)
        working-directory: oms-core
        run: ./gradlew integrationTest --no-daemon
      - name: Upload test reports
        if: failure()
        uses: actions/upload-artifact@v4
        with:
          name: test-reports-oms-core-integration
          path: oms-core/build/reports/tests/
          if-no-files-found: ignore
```

Notes on the workflow:
- **The Gradle task lists mirror the local commands.** oms-core gets `assemble test`, the same as
  its part of root `buildAll`. The other builds get `assemble check`, which is their `verify`
  command, and for oms-contracts it includes the contract-folder guard. The integration job runs
  exactly oms-core's `integrationTest`. A push run therefore never runs `integrationTest`; a nightly
  or manual run runs the unit jobs plus `integrationTest`, which together equal `checkAll`.
- **Every job carries its module in `matrix.include[].module`**, even the single-entry ones, except
  `integration`, which is oms-core's second half. This is what the coverage test (AC-2) reads.
- **No job has `needs`.** With `fail-fast: false`, a failing module never cancels or skips
  another (AC-3).
- **Job names are the module names**, so a red run names the broken module.

### 2. `gradlew` mode (AC-7)

`git update-index --chmod=+x oms-price-service/gradlew`. The file content is unchanged.

### 3. Workflow test: `specs/tools/ci-workflow.test.mjs`

It parses `.github/workflows/build.yml` with `js-yaml`, loaded through `createRequire` from
`tools/okf-check/node_modules`. If that is not installed, the test fails with the message
`run npm ci --prefix tools/okf-check`. The `spec-tooling` job installs it first.

It exports nothing. Its helper `coveredModules(workflow)` returns every
`jobs.*.strategy.matrix.include[].module`, and `requiredModules(config)` returns each config module
with a non-empty `verify`, plus `oms-knowledge-base`.

### 4. Run check: `specs/changes/SPEC-0096-…/check-runs.mjs`

This verify-time script uses Node 22's `fetch` against `https://api.github.com/repos/tbaderts/oms`
and needs no token. It takes `--push <sha>` and `--dispatch`:
- `--push <sha>` finds the `build` run with `event=push` and that `head_sha` (AC-4, AC-5);
- `--dispatch` finds the latest `build` run with `event=workflow_dispatch` whose head commit has
  `build.yml`, that is, any commit at or after the push (AC-6).

It prints PASS or FAIL per AC and exits 1 on any failure. It is not shipped. It is the evidence for
the ACs that need a real run.

### 5. Knowledge base

- `delivery/ci-cd.md`: add `build` to "What runs today" with its triggers and jobs. Rewrite "What
  does not exist yet": build-and-test CI now exists; image publishing and deployment do not; the
  okf-check and spec-tooling checks now run on push.
- `technical-debt-register.md`: delete the TD-13 row, as the register's own rule says ("a ticket
  that removes one deletes its row"), and bump `updated`.

| Proposal: What Changes | Where |
|---|---|
| A workflow on push that builds and unit-tests every module, per module | §1, jobs `gradle`, `npm`, `node` |
| The full set nightly, manually, and on the `run-integration` label | §1, job `integration` and its `if` |
| A failed run marks the commit red | GitHub default for a failed run; AC-3 and AC-4 |
| The `oms-price-service/gradlew` executable bit | §2 |
| ci-cd.md and TD-13 | §5 |

## Contract Changes

None. No OpenAPI or Avro file is touched.

## Data & Persistence

None. No tables or migrations.

## Events & Messaging

None. No topics or messages.

## Domain, State & Orchestration

None. No order behaviour changes. The workflow decides which jobs run from the event alone:
- `push` to `main`: `gradle`, `npm`, `node`;
- `schedule` or `workflow_dispatch`: all four jobs;
- `pull_request`: the same three as a push, plus `integration` when the label `run-integration` is
  present.

## Alternatives & Decisions

- **One workflow with four jobs**, rather than one workflow per module. A single run per commit
  gives one red/green status, the module matrix keeps one job per module, and the coverage test
  reads one file. Rejected: per-module workflows with `paths:` filters. Each push would then test
  only what changed, which defeats the goal: a change in oms-contracts would not rebuild its
  consumers unless every filter listed every dependency.
- **Run every module on every push**, with no path filters. This is the goal's wording. The cost is
  Actions minutes, which are free for this public repository.
- **JDK from `actions/setup-java` (Temurin 25)**, rather than Gradle toolchain auto-provisioning.
  Provisioning would need the foojay resolver plugin in six `settings.gradle` files: a build change
  for CI's sake (P-17). With setup-java, the toolchain finds the JDK on the runner.
- **`gradle/actions/setup-gradle@v4` for caching.** It is the Gradle team's official action. It
  adds no dependency to the build, only a CI step. Rejected: `setup-java`'s `cache: gradle`, which
  caches less (no configuration cache, no wrapper distributions per build).
- **YAML in the test through okf-check's `js-yaml`**, rather than a new dependency or a hand-written
  parser. `js-yaml` is already in the repository's lock files, so there is no new dependency (P-17).
  The cost is a cross-folder `require`, made explicit by the failure message. Rejected: a
  `package.json` in `specs/tools`, which would add an install step to every repository the engine
  is installed into; regex checks on the YAML, which are fragile.
- **`npm ci`, not `npm install`**, for reproducible installs from the lock files.
  - Changed if needed: oms-ui's Gradle `npmInstall` uses plain `npm install` because of a
    peer-dependency issue. If `npm ci` fails in `oms-ui/frontend` for the same reason, the npm job
    for oms-ui uses `npm install`, recorded here.
- **AC-8 "TD-13 is marked resolved"** is done by deleting its row, as the register's convention
  says. The ci-cd.md text records the resolution.
- **Testcontainers tests of the streaming service and the simulator stay in the push run**, as the
  proposal assumed. If a push run exceeds 20 minutes because of them, a follow-up splits them as
  SPEC-0091 did for oms-core. This ticket does not.
- **The label trigger includes `opened`, `synchronize` and `reopened`**, so a pull request also gets
  the unit jobs, and the integration job keeps running on later pushes to a labelled pull request.
- **Changed during implementation (T-8), after the first push run (c9e648b, run 47371159120).**
  - Six jobs passed: oms-contracts, oms-core, oms-streaming-service, oms-exchange-simulator and
    oms-knowledge-base, and the integration job was skipped. Five jobs failed, for four reasons.
    Each fix is small and changes no product behaviour, as the Risks section allows:
  - *oms-price-service and spec-tooling:* the pushed commit had `oms-price-service/gradlew` at
    100644. Gradle exited with 126, and the AC-7 test failed. T-2's mode change is staged again.
  - *oms-ui (npm):* `oms-ui/frontend/.gitignore` excluded `package-lock.json`, so setup-node had
    no cache key and `npm ci` had no lock file. The lock file is now tracked (checked to match
    `package.json`), as mission-control's already is. Rejected: `npm install` without a lock file,
    which is not reproducible.
  - *oms-ui (Gradle):* with `CI=true`, which GitHub sets, `react-scripts build` turns eight
    existing `react-hooks/exhaustive-deps` warnings into errors. The Build and test step sets
    `CI=false` for oms-ui only, the same as developers' builds and the Docker build. Fixing the
    hook dependencies changes UI behaviour and is a follow-up (SPEC-0110 rebuilds this frontend).
  - *mission-control:* not a Linux problem. Its test helper `test/support/stubRegistry.ts`
    registered only the enum schemas before the target, so `OrderMessage`'s new `OrderNotice`
    record (SPEC-0094) was an undefined type, and `EventConsumer.test.ts` failed on every
    platform. The helper now also registers the other records, in dependency order. This is the
    kind of break the workflow exists to find. mission-control and oms-ui are added to the
    ticket's modules, so `spec verify` covers them.

## Risks & Mitigations

- **A module that has only been built on Windows fails on Linux.** Possible causes are line
  endings, file-name case, or a `.bat` assumption (oms-ui's `verify` uses `gradlew.bat`, the
  workflow uses `./gradlew`).
  - Mitigation: the push run in AC-4 is the test.
  - A fix needed for a module to build on Linux is in scope (proposal) if it is small and not a
    behaviour change. Each such fix is added to tasks.md and recorded here.
  - Anything larger blocks the ticket.
- **Flaky tests turn the run red** (known: `TwoInstanceIntegrationTest`, in the integration job).
  - Mitigation: AC-6 needs one green manual run. A flaky failure is re-run once, and recorded in
    verification.md with the job link.
  - Making the test stable is out of scope.
- **The runner lacks Docker, or JDK 25 is not available in setup-java.** Both exist today on
  `ubuntu-latest` and Temurin. If not, the ticket blocks.
- **Long runs.** The oms-ui Gradle job downloads Node and runs the React build. Caching via
  setup-gradle and setup-node keeps repeat runs short. Duration is not an AC; it is reported in
  verification.md.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `specs/tools/ci-workflow.test.mjs#triggers on push to main, nightly, manually and on labelled pull requests` | `on.push.branches` is `[main]`, `on.schedule[0].cron` exists, `workflow_dispatch` is present, and `on.pull_request.types` includes `labeled` |
| AC-1 | unit | `ci-workflow.test.mjs#integration job runs only nightly, manually or with the run-integration label` | `jobs.integration.if` names `schedule`, `workflow_dispatch` and `run-integration` and nothing else; `gradle`, `npm` and `node` have no `if` |
| AC-2 | unit | `ci-workflow.test.mjs#every module in specs/config.json has a job` | `requiredModules(config)` ⊆ `coveredModules(workflow)` for the real files |
| AC-2 | unit | `ci-workflow.test.mjs#a module missing from the workflow is reported` | With a config copy plus a module `extra-module` with `verify: ["x"]`, the missing set is exactly `["extra-module"]` |
| AC-3 | unit | `ci-workflow.test.mjs#modules fail independently` | Every job with a matrix has `fail-fast: false`, and no job has `needs` |
| AC-4 | e2e | `check-runs.mjs --push <sha>` | The `build` push run for the commit has conclusion `success`, and its jobs include one successful job per required module (gradle ×6, npm ×2, node ×2) |
| AC-5 | e2e | `check-runs.mjs --push <sha>` | In that run, `oms-core integration tests` is `skipped`. The `oms-core` job's `Build and test` step succeeded, and no step of the run is named `Integration tests (oms-core integrationTest)` with conclusion other than `skipped` |
| AC-6 | e2e | `check-runs.mjs --dispatch` | The latest `workflow_dispatch` run of `build` has conclusion `success`, and its step `Integration tests (oms-core integrationTest)` has conclusion `success` |
| AC-7 | unit | `ci-workflow.test.mjs#every gradlew is executable in git` | `git ls-files -s` gives mode `100755` for every `*/gradlew` and the root `gradlew` |
| AC-8 | e2e | `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `ci-workflow.test.mjs#ci-cd page lists the build workflow and TD-13 is gone` | 0 errors; `delivery/ci-cd.md` contains `build.yml`; the debt register has no `| TD-13 |` row |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | No contract touched. The oms-contracts job runs `check`, which includes the contract-folder guard, so CI now enforces P-01 on every push |
| P-02 | Specification before code, generated models only | n/a | No API or message change |
| P-03 | Never edit generated code | n/a | Nothing under `build/generated*` |
| P-04 | Contracts evolve compatibly | n/a | No contract change |
| P-05 | Every state change is recorded in the event log | n/a | No order state change |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka code |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No order updates or commands. Runs are independent; a re-run of a workflow has no side effects (`contents: read`) |
| P-09 | Commands and queries stay separate | n/a | No API change |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transition |
| P-11 | Layering and conventions | comply | The workflow sits beside `spec-gates.yml` and uses the same actions and Node version. The test follows `spec.test.mjs` (`node:test`, `assert/strict`) |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No API errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | `ci-workflow.test.mjs` is written and seen failing before `build.yml` exists (AC-1, AC-2, AC-3, AC-7, AC-8). `check-runs.mjs` proves AC-4 to AC-6 against real runs |
| P-15 | Observability | comply | Each module is its own job, and failed Gradle jobs upload their test reports as artifacts |
| P-16 | Security | comply | `permissions: contents: read`, no secrets used, no `pull_request_target` (fork code never gets write tokens). The API check needs no token |
| P-17 | Simplicity and dependencies | comply | No new library: `js-yaml` already exists in okf-check. The CI actions (`setup-java`, `setup-gradle`, `upload-artifact`) are justified in Alternatives & Decisions. No `build.gradle` or `settings.gradle` change |
| P-18 | Modules build standalone | comply | Each Gradle job runs one module's own `gradlew` from its directory, exactly the standalone build P-18 asks for, and that is now checked on every push |
| P-19 | Documentation follows behaviour | comply | ci-cd.md and the debt register are updated (Knowledge Base Updates) |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/ci-cd.md`:
  - add `build` to "What runs today": push to `main` (unit jobs per module), nightly 02:00 UTC,
    manual, and pull requests labelled `run-integration` (plus integration);
  - replace "No build-and-test CI" in "What does not exist yet";
  - add `.github/workflows/build.yml` to `sources`;
  - bump `updated`.
- `oms-knowledge-base/architecture/technical-debt/technical-debt-register.md`: delete the TD-13
  row and bump `updated`.
