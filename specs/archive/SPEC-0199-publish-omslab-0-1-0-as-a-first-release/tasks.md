# Tasks — SPEC-0199: Publish OMSLab 0.1.0 as a first release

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
> 7. Last task: `Run the policy check` with verify: `node specs/tools/spec.mjs check` exits 0. The
>    full `spec verify` run comes at the verify stage, after the reviews
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Add the release check with its tests: modules with different versions, a module without a version, a release version without a changelog entry (AC-2, AC-3)
  - files: tools/release-check/release-check.mjs, tools/release-check/release-check.test.mjs
  - verify: `node --test --test-name-pattern "AC-2|AC-3" tools/release-check/release-check.test.mjs` passes
- [x] **T-2** Let `bootJar` write `application.jar` in the five services and let the Dockerfiles copy it, test first (AC-7)
  - files: oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui: build.gradle and Dockerfile
  - verify: `node --test --test-name-pattern "AC-7" tools/release-check/release-check.test.mjs` passes, and after `./gradlew bootJarAll` each `build/libs` has an `application.jar`
- [x] **T-3** Write the changelog entry for 0.1.0, test first (AC-4)
  - files: CHANGELOG.md
  - verify: `node --test --test-name-pattern "AC-4" tools/release-check/release-check.test.mjs` passes
- [x] **T-4** Set version 0.1.0 in the seven Gradle modules (AC-1)
  - files: oms-*/build.gradle
  - verify: `node tools/release-check/release-check.mjs` prints `7 modules at 0.1.0`, and `./gradlew -q properties --property version` in each module prints `version: 0.1.0`
- [x] **T-5** Add the status note and correct the quick start, test first; correct the same commands in CLAUDE.md and two module READMEs (AC-5, AC-6)
  - files: README.md, CLAUDE.md, oms-streaming-service/README.md, oms-exchange-simulator/README.md
  - verify: `node --test tools/release-check/release-check.test.mjs` and `node tools/docs-check/docs-check.mjs` pass
- [x] **T-6** Run the release check in `spec verify` and on every push, test first (AC-8)
  - files: specs/config.json, .github/workflows/build.yml, specs/tools/ci-workflow.test.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test` passes
- [x] **T-7** Update the knowledge base: release steps, version rule, jar name, first start, log (AC-6, AC-8)
  - files: oms-knowledge-base/delivery/ci-cd.md, infrastructure/local-docker-stack.md, architecture/patterns/service-template.md, log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs` pass
- [x] **T-8** Build all five images from a fresh clone with the quick start's commands, and again with a `0.0.1-SNAPSHOT` jar left in `build/libs`; images get other names, which are deleted afterwards (AC-6, AC-7)
  - files: none in the repository
  - verify: both builds exit 0, and the manifest of the jar in each image says `Implementation-Version: 0.1.0`
- [x] **T-9** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-3 comes before T-4, so that the release check passes as soon as the version is a release version.
- T-8 runs on a clone with this ticket's uncommitted changes applied, since the commit comes after
  `spec verify`.
- The start commands in the READMEs of oms-core, oms-price-service, oms-ui and mission-control and in
  `tools/mission-control.md` were corrected as well, partly at the verify stage (F-6, F-7).
