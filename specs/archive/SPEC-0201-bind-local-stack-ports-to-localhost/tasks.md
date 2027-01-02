# Tasks — SPEC-0201: Bind local stack ports to localhost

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

- [x] **T-1** Record the ports of the current compose file for the later comparison (AC-3)
  - files: none in the repository; the list goes to the scratchpad and its result into verification.md
  - verify: `docker compose --profile two-instances config --format json` gives 24 host and container pairs
- [x] **T-2** Declare the compose file and the stack page as inputs of oms-core's `test` task (AC-1)
  - files: oms-core/build.gradle
  - verify: `cd oms-core && ./gradlew test --tests '*ComposeTwoInstanceOptionTest' --info` lists the task as not up to date after a changed line in docker-compose.yml, and passes
- [x] **T-3** Bind every published port to 127.0.0.1, after the failing tests for the rule, the detection of open ports and the ports of the page (AC-1, AC-2, AC-3)
  - files: oms-core/src/test/java/org/omslab/core/config/ComposePublishedPortsTest.java, oms-core/src/test/java/org/omslab/core/config/ComposeTwoInstanceOptionTest.java, docker-compose.yml
  - verify: `cd oms-core && ./gradlew test --tests '*ComposePublishedPortsTest' --tests '*ComposeTwoInstanceOptionTest'` passes
- [x] **T-4** Compare the ports with the list of T-1, and check PGADMIN_PORT (AC-3)
  - files: none
  - verify: the 24 pairs are the same, every `host_ip` is 127.0.0.1, and `PGADMIN_PORT=5051` changes only pgAdmin's host port
- [x] **T-5** Describe who can reach the ports on the stack page, after a failing test for the section (AC-5)
  - files: ComposePublishedPortsTest.java, oms-knowledge-base/infrastructure/local-docker-stack.md
  - verify: `cd oms-core && ./gradlew test --tests '*ComposePublishedPortsTest'` passes, and a container on the network `oms_app-net` reaches `http://alloy:4318`
- [x] **T-6** Update the other pages and the log (AC-5)
  - files: oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` report 0 errors
- [x] **T-7** Try the published ports on running containers through localhost and through the other addresses of the computer (AC-4)
  - files: none
  - verify: every open port answers on 127.0.0.1 and is refused on each other address; recorded for verification.md
- [x] **T-8** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

T-7 uses the containers that do not need a build. The scenario suite of AC-4 runs in `spec verify`.
