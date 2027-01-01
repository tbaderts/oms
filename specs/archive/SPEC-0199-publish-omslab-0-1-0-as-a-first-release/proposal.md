# Proposal — SPEC-0199: Publish OMSLab 0.1.0 as a first release

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

OMSLab is a public showcase, but a visitor has nothing fixed to look at. The repository has no tags
and no release notes, and every Gradle module has the version `0.0.1-SNAPSHOT`
(`oms-knowledge-base/delivery/ci-cd.md` → Versions). The only thing to try is whatever `main` holds.

The README describes a complete order management system and never says that it is experimental. It
mentions the simulated venue as one feature among many. A reader can take it for software that is
ready for live trading, and the development passwords in the quick start make that a costly mistake.

Two faults stand in the way of a release:

- **The images only build from a snapshot.** All five Dockerfiles pick up
  `build/libs/*-SNAPSHOT.jar`. With the version `0.1.0` no file matches and the build fails.
- **The quick start does not work on a fresh clone.** It says that `docker compose up -d` builds and
  starts everything. Four of the five service images copy a jar that must be built first, with
  `./gradlew bootJarAll`, and the README does not say so.

If we do nothing, the showcase stays a moving target that a first-time visitor cannot start.

## What Changes

- Every Gradle module has the version `0.1.0`.
- A `CHANGELOG.md` in the repository root holds the release notes. Its first entry, 0.1.0, says what
  the system does and lists the known limits.
- The README has a short **Status** note directly above the overview. It says that OMSLab is
  experimental, that its venue is simulated, and that it is not for live trading.
- The README's quick start works from a fresh clone: it builds the jars before the stack.
- The service images build for a release version as well as for a snapshot version.
- A check fails when the modules' versions differ or a release version has no changelog entry. It
  runs in CI.
- The knowledge base describes how to make a release, step by step.

## Scope

### In scope

- The versions of the seven Gradle modules, and the five Dockerfiles that depend on them.
- `CHANGELOG.md`, and the README's status note and quick start.
- The version check.
- The release steps in `oms-knowledge-base/delivery/ci-cd.md`.

### Out of scope

- Creating the tag `v0.1.0` and the GitHub release. They publish the commit that this ticket
  produces, so they come after it is pushed and CI is green. The maintainer runs the documented
  commands, or asks for them to be run.
- Publishing container images or Maven artifacts, and a workflow that automates releases.
- Registering `omslab.org`, creating the GitHub organisation, and moving or renaming the repository.
  The release does not depend on them.
- The GitHub description and topics, `SECURITY.md`, `CONTRIBUTING.md` and a website.
- The versions of the OpenAPI contracts, which follow the contracts, and of `mission-control` and the
  `oms-ui` front end, which are npm packages that are not published.
- Changing the development passwords of the local stack.

## Acceptance Criteria

- **AC-1** — Given the repository, when each of the seven Gradle modules is asked for its version,
  then each one reports `0.1.0`.
- **AC-2** — Given one module whose version differs from the others, when the version check runs,
  then it exits non-zero and names that module and both versions.
- **AC-3** — Given a version without `-SNAPSHOT` that has no entry in `CHANGELOG.md`, when the version
  check runs, then it exits non-zero and names the version. Given a `-SNAPSHOT` version without an
  entry, then it exits 0.
- **AC-4** — Given the repository, when `CHANGELOG.md` is read, then it has an entry for 0.1.0 with a
  date, a non-empty list of what the release contains and a non-empty list of known limits.
- **AC-5** — Given the repository, when `README.md` is read, then a Status note stands before the
  Overview heading and contains "experimental", "simulated venue" and "not for live trading".
- **AC-6** — Given a fresh clone of the repository, when the quick start's build commands are run in
  the order given, then the images of all five services build.
- **AC-7** — Given a `build/libs` folder that still holds a jar of `0.0.1-SNAPSHOT`, when the
  documented commands build a service image at version 0.1.0, then the build succeeds and the image
  holds the 0.1.0 jar.
- **AC-8** — Given the build workflow, when a commit is pushed to `main`, then the version check is
  one of the checks that run.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-knowledge-base, spec-tooling; also `README.md` and `CHANGELOG.md`, which belong to no module |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none; no behaviour changes. Jar names change from `*-0.0.1-SNAPSHOT.jar` to `*-0.1.0.jar` |
| Knowledge base | `delivery/ci-cd.md` (Versions, Known gaps, release steps), `infrastructure/local-docker-stack.md` if it describes the first start, `log.md` |

SPEC-0198 is in progress and has uncommitted changes in `ci-cd.md`, `log.md`, `specs/config.json` and
`specs/tools/ci-workflow.test.mjs`. Implementation starts after it is committed.

## Open Questions

- [resolved] Showcase or product? → Showcase, decided by the maintainer on 2027-01-01. The name
  OMSLab stays.
- [resolved] Which version? → 0.1.0. A version below 1.0 tells readers that things may still change.
- [resolved] Does the release wait for the domain and the GitHub organisation? → assumption: no.
  GitHub redirects the old links if the repository moves later.
- [resolved] Which version does `main` have after the release? → assumption: `0.2.0-SNAPSHOT`, set as
  the last release step, after the tag. Builds of later commits then cannot be taken for the release.
- [deferred] Should container images be published, so that visitors need no build? → safe to defer:
  the quick start works without them, and a later release can add them.
