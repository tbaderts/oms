# Design — SPEC-0199: Publish OMSLab 0.1.0 as a first release

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Versions.** Each of the seven `oms-*/build.gradle` files has its own line
  `version = '0.0.1-SNAPSHOT'`. The modules are the `includeBuild` entries of the root
  `settings.gradle`. Nothing reads the version except the jar names.
- **Images.** `bootJar` writes `build/libs/<module>-<version>.jar`, and `jar` writes
  `<module>-<version>-plain.jar` next to it. The Dockerfiles of oms-core, oms-streaming-service,
  oms-exchange-simulator and oms-price-service copy `build/libs/*-SNAPSHOT.jar` from the host.
  oms-ui builds its jar inside the image and copies it with the same pattern. Gradle does not delete
  the jar of an earlier version, so a pattern that matches every version would match two files after
  a version change, and `COPY` would fail.
- **Fresh clone.** The two `.env` files that compose reads are tracked. Only the four jars are missing.
- **Who else builds.** `reset-databases.mjs` runs `buildAll`. The scenario suite (SPEC-0198) deletes
  every `*.jar` in `build/libs` and runs `bootJar`. Neither depends on the jar's name.
- **Checks.** `tools/ci-status` is the closest example: a small Node CLI with a `node --test` file
  that runs in the `verify` list of `spec-tooling` and in the `node` job of `build.yml`.
  `ci-workflow.test.mjs` fails when a verify command is missing in CI, and `spec.test.mjs` holds the
  exact `verify` and `inputs` lists of `spec-tooling`.
- **Pages read:** `delivery/ci-cd.md`, `delivery/testing.md`, `infrastructure/local-docker-stack.md`,
  `architecture/patterns/service-template.md`, `capabilities/index.md`.

## Approach

| What changes (proposal) | Where |
|---|---|
| Version 0.1.0 | the `version` line of the seven `build.gradle` files |
| Images build for any version | `bootJar` of the five services writes the fixed name `application.jar`; the Dockerfiles copy exactly that file |
| Release notes | `CHANGELOG.md`, new |
| Status note, quick start | `README.md` |
| Version check | `tools/release-check/release-check.mjs`, new, with `release-check.test.mjs` |
| Check in CI | `specs/config.json` (`spec-tooling`) and `.github/workflows/build.yml` |
| Release steps | `oms-knowledge-base/delivery/ci-cd.md` |

**Fixed jar name.** Each service's `build.gradle` gets:

```groovy
// The Dockerfile copies this file, whatever the version is (SPEC-0199).
tasks.named('bootJar') {
    archiveFileName = 'application.jar'
}
```

The Dockerfiles of the four services drop the `JAR_FILE` argument and use
`COPY build/libs/application.jar application.jar`. The one of oms-ui uses
`cp build/libs/application.jar /application.jar`. The version stays readable in the jar's manifest,
where Spring Boot writes `Implementation-Version`.

**Version check.** `node tools/release-check/release-check.mjs [root]`, the repository by default:

1. Read the modules from the `includeBuild` lines of `settings.gradle`, so a new module is covered.
2. Read the one line `version = '…'` of each `<module>/build.gradle`. No such line is an error.
3. When the versions differ, take the most frequent as the expected one and print one line for each
   other module: `oms-ui: version 0.1.1, the other modules have 0.1.0`.
4. When the common version has no `-SNAPSHOT`, `CHANGELOG.md` must have a heading
   `## <version> — <YYYY-MM-DD>`. Otherwise: `CHANGELOG.md has no entry for 0.1.0`.
5. Exit 1 with all problems on stderr, or exit 0 and print `7 modules at 0.1.0`.

**CHANGELOG.md.** One entry per release, newest first: `## 0.1.0 — <date>`, then
`### What it contains` and `### Known limits`, both as lists. The content comes from the README and
the knowledge base, only what is marked as built. Known limits: the venue is simulated and no FIX
connection exists; orders that come over Kafka are not authenticated; connections in the local stack are not
encrypted and use development passwords; no backup or restore; grouping, allocation and booking are
not built; APIs, events and the database may change without a migration; no images are published.

**README status note**, directly above `## Overview`:

```markdown
> **Status: experimental.** OMSLab is a showcase and a place to learn. It trades only against a
> simulated venue, and its APIs and data formats can change with every release. It is not for live
> trading. What each release contains is in the [changelog](CHANGELOG.md).
```

It is a quote, not a section, so the section list of docs-check stays as it is.

**Quick start.** `./gradlew bootJarAll` comes before `docker compose up -d`, and before the
single-service rebuild comes that service's `bootJar`. The prerequisites say that JDK 25 is needed
and no longer "only to build outside Docker". Node.js stays optional. `CLAUDE.md` shows the same two
commands and gets the same correction.

**After this ticket** the maintainer, or an agent asked to, follows the release steps in `ci-cd.md`:
CI green, tag `v0.1.0`, GitHub release with the changelog entry as its text, then
`0.2.0-SNAPSHOT` in all modules.

## Contract Changes

None — no endpoint, schema or generated model changes. The contracts keep their own versions.

## Data & Persistence

None — no table, changelog or stored format changes.

## Events & Messaging

None — no event, topic or consumer changes.

## Domain, State & Orchestration

None — build, packaging and documentation only.

## Alternatives & Decisions

- **D1 — `bootJar` writes one fixed file name.** Rejected: the pattern `*.jar` in the Dockerfiles,
  which also matches the plain jar and the jars of earlier versions; the version as a build argument
  in compose, a second place to change for each release; cleaning `build/libs` before each build,
  which everybody would have to remember. This is a build change in five files and adds no dependency.
- **D2 — The version stays in each `build.gradle`, and a check keeps them equal.** Rejected: one
  shared `gradle.properties` or script in the root. Each module must build alone (P-18), and the
  oms-ui image does not get the root folder.
- **D3 — A tool of its own, run by `spec-tooling`.** Rejected: a rule in docs-check, which is about
  documents; a Gradle task in the root, which CI does not run because it builds module by module.
- **D4 — One verify command: the test file, which also runs the CLI on the repository.** A second
  command for the CLI would check the same thing twice.
- **D5 — No test names 0.1.0 as the current version.** It would fail at the next version. The tests
  hold that the versions are equal and that the changelog keeps its 0.1.0 entry. That the version is
  0.1.0 today is shown by Gradle's own output at the verify stage.
- **D6 — The builds from a fresh clone and with an old jar run once, as evidence.** As a test on
  every push they would build five images. The cheap part, which file each Dockerfile copies and the
  order of the quick start, is a permanent test.

## Risks & Mitigations

- **An old `application.jar` ends up in an image.** That is so today with the snapshot jar: whoever
  does not run `bootJar` gets the last build. The quick start now names the step.
- **Something outside the repository passes `JAR_FILE` or expects the old jar name.** Nothing in the
  repository does; a search found only the five Dockerfiles. The changelog names the new file.
- **The evidence build replaces the maintainer's local images.** All images have fixed names such as
  `oms-core:latest`. The fresh clone is built with a second compose file that gives the images other
  names, and only these are deleted afterwards.
- **SPEC-0198 edits the same files** (`config.json`, `ci-cd.md`, `log.md`, and its stack check builds
  the images). Implementation starts only after it is committed.
- **`spec verify` is long**: all modules and the running stack. It needs Docker and a free stack.

## Test Strategy

New tests are in `tools/release-check/release-check.test.mjs` (`node --test`), written first.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | script + unit | `release-check.test.mjs`: "the modules of this repository have one version"; at verify, the `version` property printed by Gradle in each module | The CLI exits 0 on the repository and reports 7 modules; Gradle prints 0.1.0 seven times |
| AC-2 | unit | same file: "a module with another version is reported" | On a copy of the build files with one version changed: exit 1, and the output has the module and both versions. A module without a version line is reported too |
| AC-3 | unit | same file: "a release version needs a changelog entry" | Release version without entry, and without a changelog file: exit 1, version named. `-SNAPSHOT` without entry: exit 0. `0.1.0` is not satisfied by an entry for `0.1.01` or `10.1.0` |
| AC-4 | unit | same file: "the changelog describes 0.1.0" | Dated heading, at least one list item under each of the two sub-headings |
| AC-5 | unit | same file: "the README says what OMSLab is not" | The note stands before `## Overview` and has the three phrases |
| AC-6 | unit + script | same file: "the quick start builds the jars before the stack"; at verify, the commands in a fresh clone | `bootJarAll` precedes the first `docker compose up`; in the clone `./gradlew bootJarAll` and `docker compose build` exit 0 for all five services |
| AC-7 | unit + script | same file: "every image copies the jar that bootJar writes"; at verify, a build with a `0.0.1-SNAPSHOT` jar left in `build/libs` | No Dockerfile has a pattern or a version, and each service sets the fixed name; the manifest in the image says `Implementation-Version: 0.1.0` |
| AC-8 | unit | `specs/tools/ci-workflow.test.mjs`: "every verify command runs in CI" (existing) and "the release check runs on every push" (new) | `build.yml` runs the test file on push |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is touched |
| P-02 | Specification before code, generated models only | n/a | No API or message change |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` is edited |
| P-04 | Contracts evolve compatibly | n/a | The contracts do not change |
| P-05 | Every state change is recorded in the event log | n/a | No state change |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging change |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No command or update path changes |
| P-09 | Commands and queries stay separate | n/a | No application code changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition changes |
| P-11 | Layering and conventions | comply | The new tool follows `tools/ci-status`: one CLI file and one test file |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No API |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Tests first in `release-check.test.mjs`; AC-1, AC-6 and AC-7 also have a recorded run (D5, D6) |
| P-15 | Observability | n/a | No new flow |
| P-16 | Security | comply | No secrets; the changelog and README say that the stack uses development passwords and plain connections |
| P-17 | Simplicity and dependencies | comply | No new dependency; the build change is D1 |
| P-18 | Modules build standalone | comply | Each module keeps its own version line (D2); `spec verify` checks every module |
| P-19 | Documentation follows behaviour | comply | The pages below |

## Knowledge Base Updates

- `delivery/ci-cd.md`: the version rule and the release check, the release steps, the jar name, the
  check in the job and verify tables; "Known gaps" keeps only what is still missing.
- `infrastructure/local-docker-stack.md`: the first start builds the jars first.
- `architecture/patterns/service-template.md`: the container row names the fixed jar.
- `log.md`: an entry for the release.

- `tools/mission-control.md`: the start command (added at the verify stage, finding F-7).

Outside the knowledge base: `README.md`, `CLAUDE.md`, and the Run sections of the READMEs of
oms-streaming-service and oms-exchange-simulator, which show a rebuild without the jar. Changed during
implementation: oms-core, oms-price-service, oms-ui and mission-control have the same gap, so their
READMEs are corrected too, and the module `mission-control` is added to the ticket.
