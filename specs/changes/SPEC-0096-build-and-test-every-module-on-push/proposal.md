# Proposal — SPEC-0096: Build and test every module on push

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Nothing builds or tests the OMS on a server. `.github/workflows/` has two workflows:
- `spec-gates` runs only on pull requests, and the single-maintainer workflow in CLAUDE.md pushes
  straight to `main`, so it almost never fires;
- `openwiki-update` regenerates documentation and has been failing on its daily schedule.

The only quality gate is local: each module's `verify` commands in `specs/config.json`, run by
`spec verify` for the modules a ticket names. A change that breaks a module the ticket did not name
is found only when someone next runs that module's checks by hand. This is debt TD-13 in the
[technical debt register](../../../oms-knowledge-base/architecture/technical-debt/technical-debt-register.md),
and ticket 2 of the [architecture review of 2026-12-04](https://claude.ai/artifact/PaGWB58ZeF8sYfuYF2ZU4r).
[CI/CD](../../../oms-knowledge-base/delivery/ci-cd.md) says the same: "No build-and-test CI."

The full run is slow. oms-core's integration tests (Testcontainers Postgres and Kafka) took most of
a 14-minute `buildAll` before SPEC-0091 split them into `integrationTest`. So the goal asks for unit
tests on every push, and integration tests nightly or on demand.

One concrete hazard is already in the tree: `oms-price-service/gradlew` is committed without its
executable bit (mode 100644), so `./gradlew` fails on Linux. A CI run would have found it.

## What Changes

- A new GitHub Actions workflow runs on every push to `main`. It builds and unit-tests every module:
  - the Gradle builds: oms-contracts, oms-core (unit tests only), oms-streaming-service,
    oms-exchange-simulator, oms-price-service and oms-ui;
  - the npm projects: oms-ui's frontend tests and mission-control's typecheck and tests;
  - the knowledge base checks (okf-check) and the spec tooling tests.

  Each module is reported separately, and one failing module does not stop the others.
- The same workflow runs the full set, oms-core's `integrationTest` included:
  - nightly;
  - on demand, from the Actions tab;
  - on a pull request carrying the label `run-integration`.
- A failed run marks the commit red on GitHub, and GitHub's default notification emails the pusher.
- `oms-price-service/gradlew` gets its executable bit.
- `delivery/ci-cd.md` and TD-13 in the technical debt register are updated.
- No module code, contract, schema or runtime behaviour changes.

## Scope

### In scope

- One workflow for build and test, on push, nightly, manual and labelled pull requests.
- Per-module jobs, so the failing module is named in the run.
- Fixing what stops a module from building on a clean Linux runner, if that is found while wiring
  it up (for example the `gradlew` mode). Every such fix is listed in the design.
- A check, in the spec tooling tests, that the workflow keeps covering every module in
  `specs/config.json`.
- The knowledge base pages named above.

### Out of scope

- Building or publishing Docker images, and deployment (TD for release and deploy).
- Running `spec-gates` on push. That is a separate change to an existing workflow.
- Fixing the failing `openwiki-update` workflow.
- Branch protection, required checks, or moving to pull requests.
- Making slow or flaky tests faster or stable (for example `TwoInstanceIntegrationTest`), beyond
  what is needed for the first green run.
- Notifications other than GitHub's own (Slack, email lists).

## Acceptance Criteria

- **AC-1** — Given the workflow file, when the spec tooling tests run, then a test asserts that the
  workflow triggers on `push` to `main`, on a nightly `schedule`, on `workflow_dispatch` and on
  `pull_request` of type `labeled`, and that the integration job runs only for the schedule, a
  manual run, or a pull request labelled `run-integration`.
- **AC-2** — Given `specs/config.json` lists the modules, when the spec tooling tests run, then a
  test asserts that every module with a non-empty `verify` list, plus `oms-knowledge-base`, has a
  job or matrix entry in the workflow. Adding a module to `config.json` without adding it to the
  workflow fails that test.
- **AC-3** — Given one module's job fails, when the push run finishes, then the other modules' jobs
  still ran to completion (no fail-fast, no `needs` on a sibling module) and the run's conclusion is
  `failure`. A test asserts `fail-fast: false` and the absence of cross-module `needs`; the real
  run's job list shows it.
- **AC-4** — Given the commit that adds the workflow is pushed to `main`, when its push run
  finishes, then the GitHub API
  (`GET /repos/tbaderts/oms/actions/runs?event=push&head_sha=<sha>`) reports the run with
  conclusion `success`, with one successful job per module.
- **AC-5** — Given the push run of AC-4, when its jobs and steps are listed through the public jobs
  API (`GET …/actions/runs/<id>/jobs`), then the integration job is `skipped`. The oms-core job
  has a successful step that runs the unit tests and no step that runs `integrationTest`.
- **AC-6** — Given the workflow is started with `workflow_dispatch`, when the run finishes, then the
  API reports conclusion `success`, and the integration job's step that runs oms-core's
  `integrationTest` has conclusion `success`.
- **AC-7** — Given `oms-price-service/gradlew` in the index, when `git ls-files -s` lists it, then
  its mode is `100755`, like every other `gradlew`.
- **AC-8** — Given the knowledge base, when `okf-check` runs, then it reports 0 errors.
  `delivery/ci-cd.md` lists the new workflow in "What runs today", and TD-13 is marked resolved.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling (the workflow and its test), oms-knowledge-base (ci-cd.md, the debt register), oms-price-service (`gradlew` mode only) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. Every push to `main` now starts a GitHub Actions run, which uses the repository's Actions minutes (free for public repositories) |
| Knowledge base | `delivery/ci-cd.md`, `architecture/technical-debt/technical-debt-register.md` (TD-13) |

## Open Questions

- [resolved] AC-4 and AC-6 need a real run on GitHub, which needs a push to `main`. CLAUDE.md
  leaves pushing to the maintainer. → assumption: at verify, the ticket blocks and asks the
  maintainer to review and push the commit, and to start one manual run. The agent then reads both
  runs through the public GitHub API, with no credentials. **Please confirm at approval**, or say
  if the agent should push instead.
- [resolved] What does "on a label" mean when work goes straight to `main` without pull requests?
  → assumption: a pull request labelled `run-integration` runs the integration job. A manual run
  (`workflow_dispatch`) covers the same need today, and the label is ready if the team moves to
  pull requests. Cheap to change.
- [resolved] Which hour for the nightly run? → assumption: 02:00 UTC. Cheap to change.
- [resolved] Should the push run also include the streaming service's and the exchange simulator's
  Testcontainers tests, which are not split from their unit tests? → assumption: yes. Their `check`
  is what their `verify` runs, and GitHub's Ubuntu runners have Docker. If they prove too slow, the
  design may split them as SPEC-0091 did for oms-core.
- [deferred] Making the integration job required, or adding branch protection → safe to defer:
  this ticket only reports. Nothing blocks a push.
