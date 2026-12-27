---
type: Methodology
title: "Continuous Integration and Delivery"
description: "What runs automatically when the OMS changes: the build workflow that tests every module on push, the spec-gates and OpenWiki GitHub workflows, the per-module verify commands, and what does not exist yet (image publishing, deployment)."
tags: [ci, cd, github-actions, quality-gates]
status: draft
updated: "2026-12-27T07:41:34Z"
sources:
  - resource: "repo:.github/workflows/build.yml"
  - resource: "repo:specs/tools/ci-workflow.test.mjs"
  - resource: "repo:.github/workflows/spec-gates.yml"
  - resource: "repo:.github/workflows/openwiki-update.yml"
  - resource: "repo:specs/config.json"
  - resource: "repo:mission-control/vitest.config.ts"
---
# Continuous Integration and Delivery

## What runs today

| Workflow | Trigger | Does |
|---|---|---|
| `build` (`build.yml`, SPEC-0096) | push to `main`; pull requests | Builds and unit-tests every module, one job per module (below) |
| `build`, integration job | nightly 02:00 UTC, manual (Actions tab), pull request labelled `run-integration` | Additionally runs oms-core's `integrationTest` (Testcontainers Postgres and Kafka) |
| `spec-gates` | pull request | `node specs/tools/spec.mjs ci`: the policy rules on the PR diff, and every gate that active tickets have already passed |
| `openwiki-update` | daily 08:00 UTC, manual | Regenerates the OpenWiki pages and opens a PR with them |

### The build workflow

Every module is its own job, and none waits for another. A red run names the broken module, and
one failure does not stop the rest. A failed Gradle job uploads its test reports as an artifact.

| Job | Modules | Runs |
|---|---|---|
| `gradle` (Java 25, Temurin) | oms-contracts, oms-kafka-errors, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui | `./gradlew assemble check` in the module, as its `verify` |
| `gradle` | oms-core | `./gradlew assemble test`: unit tests only, as in the root `buildAll` |
| `npm` (Node 22) | oms-ui frontend; mission-control | `npm test` (Vitest, one run); `npm run typecheck && npm test` |
| `node` (Node 22) | oms-knowledge-base; spec-tooling; docs | `okf-check` (errors fail it, warnings do not); `node --test` in `specs/tools` and `tools/spec-hooks/check-hooks.test.mjs`; `npm ci`, docs-check and its tests in `tools/docs-check` |
| `integration` | oms-core | `./gradlew integrationTest`; not on push |

The unit jobs plus the integration job together are the root `checkAll`. The streaming service's
and the exchange simulator's Testcontainers tests are not split from their unit tests, so they run
on every push. `specs/tools/ci-workflow.test.mjs` fails if a module in `specs/config.json` has no
job in `build.yml`, so a new module cannot be forgotten. It also fails if `build.yml` or
`spec-gates.yml` pins an action at any ref other than the major it expects (SPEC-0115); bump both together.
mission-control's Vitest config has two projects (SPEC-0115): `ui` runs `test/ui/**` in jsdom, and
`node` runs `test/server/**` and `test/repo/**` in node, so a new test folder must be added to one
of them. oms-ui's browser end-to-end test
(`npm run e2e`, SPEC-0110) is not in CI: it needs the compose stack, which CI does not start, so it
is run on demand ([Testing](testing.md)).

The local quality gate is unchanged: each module's `verify` commands in `specs/config.json`, which
the spec workflow runs before a ticket can be verified:

| Module | Verify |
|---|---|
| oms-contracts, oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service | `./gradlew check` |
| oms-ui | `npm test`, plus the Gradle check |
| mission-control | `npm run typecheck`, `npm test` |
| oms-knowledge-base | Run from `oms-knowledge-base/` (SPEC-0121): `okf-check` on the knowledge base, the okf-check tests, `check-kb-refs`, docs-check, and the docs-check tests. They need `npm ci --prefix tools/okf-check` and `npm ci --prefix tools/docs-check` once per checkout |

## What does not exist yet

- **CI reports, it does not gate.** A red `build` run marks the commit and emails the pusher, but
  nothing blocks a push: there is no branch protection or required check.
- **`spec-gates` rarely runs.** Work goes straight to `main` without pull requests while the
  project has one maintainer, so a pull-request trigger does not fire.
- **No image publishing or deployment pipeline.** Images are built locally by docker-compose
  ([Release and Deploy](release-and-deploy.md)).

These are recorded in the [technical debt register](../architecture/technical-debt/technical-debt-register.md).
The register's former TD-13, "no build-and-test CI", was closed by SPEC-0096.
