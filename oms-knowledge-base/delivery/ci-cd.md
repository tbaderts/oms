---
aliases: [delivery/release-and-deploy]
type: Methodology
title: "Continuous Integration and Delivery"
description: "What runs automatically when the OMS changes and how it is built and deployed: the GitHub Actions workflows for build, spec gates and OpenWiki, the verify commands per module, Docker images, schema registration, versions and how to make a release, and what does not exist yet (image publishing, a deployment pipeline)."
tags: [ci, cd, github-actions, quality-gates, release, deploy, docker, versioning]
status: stable
updated: "2027-01-01T10:28:26Z"
sources:
  - resource: "repo:.github/workflows/build.yml"
  - resource: "repo:specs/tools/ci-workflow.test.mjs"
  - resource: "repo:tools/ci-status/ci-status.mjs"
  - resource: "repo:tools/release-check/release-check.mjs"
  - resource: "repo:.github/workflows/spec-gates.yml"
  - resource: "repo:.github/workflows/openwiki-update.yml"
  - resource: "repo:.github/workflows/openwiki-wiki-publish.yml"
  - resource: "repo:specs/config.json"
  - resource: "repo:oms-core/Dockerfile"
  - resource: "repo:oms-ui/Dockerfile"
  - resource: "repo:oms-contracts/build.gradle"
---
# Continuous Integration and Delivery

This page covers what GitHub Actions runs, what the local quality gate runs, and how the OMS is
built, versioned and started. There is no deployment beyond the local compose stack.

## GitHub workflows

Four workflow files run on GitHub.

| Workflow | Trigger | Does |
|---|---|---|
| `build.yml` | push to `main`, pull requests | Builds and unit-tests every module, one job per module |
| `build.yml`, integration job | nightly 02:00 UTC, manual, pull request labelled `run-integration` | Also runs oms-core's `integrationTest` (Testcontainers) |
| `spec-gates.yml` | pull request | `node specs/tools/spec.mjs ci`: the policy rules on the diff, and every gate that active tickets have passed |
| `openwiki-update.yml` | Mondays 08:00 UTC, manual | Regenerates the OpenWiki pages and opens a pull request with them |
| `openwiki-wiki-publish.yml` | push to `main` that changes `openwiki/` or the publishing script, manual | Replaces the GitHub wiki with the OpenWiki pages; the wiki must have been created once by hand |

## Build workflow jobs

Every module is a job of its own and none waits for another, so a red run names the broken module.
A failed Gradle job uploads its test reports as an artifact.

| Job | Modules | Runs |
|---|---|---|
| `gradle` (Java 25) | oms-contracts, oms-kafka-errors, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui | `./gradlew assemble check` |
| `gradle` | oms-core | `./gradlew assemble test`, unit tests only |
| `npm` (Node 22) | oms-ui frontend | `npm test` and `npm run lint` |
| `npm` | mission-control | `npm run typecheck && npm test` |
| `node` (Node 22) | oms-knowledge-base | `okf-check` (errors fail it, warnings do not) and its tests, `check-kb-refs` |
| `node` | spec-tooling | the tests of `specs/tools`, the hook check, the tests of `tools/ci-status` and the [release check](#versions) |
| `node` | docs | docs-check and its tests |
| `integration` | oms-core | `./gradlew integrationTest`; not on push |

The streaming service and the exchange simulator run their Testcontainers tests on every push,
because they do not split them from the unit tests ([Testing](testing.md)).

`specs/tools/ci-workflow.test.mjs` guards the workflow. It fails when a module of
`specs/config.json` has no job in `build.yml`, when a push does not run one of the `verify` commands
listed there, and when `build.yml` or `spec-gates.yml` pins an action at another major version than
it expects. It also fails for any workflow that does not limit its token with `permissions`; without
them a job gets the repository's default. The `verify` rule has two exceptions:

- oms-core's `check`: its unit tests run on every push, its integration tests nightly;
- the module `stack`, the scenarios on the running stack: no workflow runs them. Whether CI should is an
  [open decision](software-factory.md#open-decisions).

## After a push

CI does not block a push, so whoever pushes looks at the result:

```bash
node tools/ci-status/ci-status.mjs push <commit>   # waits for the runs of a commit, HEAD by default
node tools/ci-status/ci-status.mjs nightly         # the last completed nightly build
```

| Exit code | Meaning |
|---|---|
| 0 | Every run passed |
| 1 | A run failed. The output names the workflow, the failed jobs and steps, and the command that shows the log |
| 2 | Unknown: no answer from GitHub, no run within 2 minutes, not finished after 30 minutes, or cancelled |

The command needs the GitHub CLI `gh`, signed in. An agent runs it after each push and starts the next
ticket only on exit code 0; the rule is in the Git Workflow section of `CLAUDE.md`.

When a Claude Code session starts, a hook in `.claude/settings.json` runs the `nightly` form. It adds a
failed nightly to the session's context and says nothing when the nightly passed. It never stops a
session from starting. The warning comes back until a nightly passes, also when a later commit has
fixed the cause.

## Security alerts

GitHub scans the repository with its default settings; there is no workflow file for it. The results
are in the repository's Security tab.

| Scan | Covers | Runs |
|---|---|---|
| CodeQL | Java, JavaScript and TypeScript, Python, workflow files | every push to `main`, weekly |
| Dependabot alerts | the dependencies GitHub finds in the repository | when a dependency or an advisory changes |

An alert is fixed in a ticket, or dismissed on GitHub with the reason as its comment. `ci-status` does
not read alerts. CSRF protection is off in oms-core and the streaming service on purpose: a comment at
each setting says why, and a test holds the reason.

## Local quality gate

`spec verify` runs these commands for every module a ticket changes and for the modules that
`impacts` lists as its consumers, before the ticket can be closed. They are the `verify` entries of `specs/config.json`.

| Module | Verify |
|---|---|
| oms-contracts, oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service | `./gradlew check` |
| oms-ui | the frontend's `npm test` and `npm run lint`, then `./gradlew check` |
| mission-control | `npm run typecheck`, `npm test` |
| stack | `npm run verify:stack` in `mission-control`: the [scenarios on the running stack](testing.md#in-spec-verify) |
| oms-knowledge-base | `okf-check` and its tests, `check-kb-refs`, docs-check and its tests |
| spec-tooling | `node --test` in `specs/tools`, the hook check, the tests of `tools/ci-status` and the [release check](#versions) |

The knowledge base commands need `npm ci --prefix tools/okf-check` and
`npm ci --prefix tools/docs-check` once per checkout.

## Building images

The root `docker-compose.yml` builds and starts every Java service together with PostgreSQL, Kafka,
the schema registry, Keycloak and the observability stack. Mission control is not part of it. Ports and profiles are in
[Local Docker stack](../infrastructure/local-docker-stack.md).

Most Java Dockerfiles only copy the finished `build/libs/application.jar` into an
`eclipse-temurin:25-jre` or `25-jre-alpine` image, so build the jar first. Its name has no version;
the jar's manifest holds it. Without a new `bootJar`, the image gets the jar of the last build.

```bash
./gradlew bootJarAll                    # the jars of all services
docker compose up -d --build oms-core   # rebuild and restart one service
```

`oms-ui` is the exception: its image runs the Gradle build itself.

## Schemas and database on deployment

Two things must be in place before a new version of a service can work.

- **Avro schemas.** The services do not register schemas by default
  (`KAFKA_AUTO_REGISTER_SCHEMAS` is `false`). Before a service that writes a new schema starts, run
  `./gradlew registerSchemas -PregistryUrl=<url>` in `oms-contracts`. It checks every subject for
  compatibility before it registers any. The local compose stack switches auto-registration on and
  needs no such step.
- **Database.** Liquibase applies new changelogs when oms-core starts. An applied changelog is never
  edited (policy P-07).

## Versions

The seven Gradle modules always have the same version, each in its own `build.gradle`. `main` has a
`-SNAPSHOT` version between releases. `CHANGELOG.md` in the repository root describes each release.
`node tools/release-check/release-check.mjs` fails when the versions differ, or when a version without
`-SNAPSHOT` has no dated entry in the changelog. `spec verify` and every push run its tests, which
apply it to the repository.

The API contracts have versions of their own. Contracts change compatibly (policy P-04), so services can be deployed in any order once
the schemas are registered.

## Making a release

A release is a tag and a GitHub release. Nothing is published besides the source. The example makes
0.2.0 from `0.2.0-SNAPSHOT`.

1. Set the version in every module, and add the entry `## 0.2.0 — <date>` at the top of the changelog:

   ```bash
   sed -i "s/^version = '.*'/version = '0.2.0'/" oms-*/build.gradle
   node tools/release-check/release-check.mjs     # prints: 7 modules at 0.2.0
   ```

2. Commit and push, note the commit, and wait until CI has passed for it:

   ```bash
   RELEASE=$(git rev-parse HEAD)                  # right after the commit: other sessions commit here too
   node tools/ci-status/ci-status.mjs push "$RELEASE"
   ```

3. Tag exactly that commit, and create the GitHub release with its changelog entry as the text. The entry
   has no relative links, because they do not work there:

   ```bash
   git tag -a v0.2.0 -m "OMSLab 0.2.0" "$RELEASE" && git push origin v0.2.0
   awk '/^## /{p=0} /^## 0\.2\.0 /{p=1;next} p' <(git show "$RELEASE:CHANGELOG.md") > /tmp/notes.md
   gh release create v0.2.0 --verify-tag --title "OMSLab 0.2.0" --notes-file /tmp/notes.md
   ```

   While the version is below 1.0, add `--prerelease` if the release should not be shown as the latest.
4. Set the next version, `0.3.0-SNAPSHOT`, with the same `sed` command, then commit and push.

A tag that others may have fetched is never moved. Correct a mistake with the next version.

## Known gaps

- **CI reports, it does not block.** Work goes straight to `main`, and there is no branch protection
  or required check.
- **`spec-gates` rarely runs**, because it needs a pull request.
- **No browser test in CI.** `npm run e2e` needs the compose stack, which CI does not start.
- **A release is source only:** no image or Maven publishing, and no deployment pipeline or target
  beyond the local stack. The Kubernetes platform is a decision that is not built
  ([ADR-006](../architecture/decisions/ADR-006-local-kubernetes-platform.md)).
