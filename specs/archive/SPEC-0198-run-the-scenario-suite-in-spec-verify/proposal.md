# Proposal — SPEC-0198: Run the scenario suite in spec verify

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

`spec verify` runs each module's own tests. The scenario suite (SPEC-0197), the only check of what passes between
oms-core, Kafka and the exchange simulator, has to be started by hand. A ticket can therefore reach `done` with a fault
between two services, and nothing in its evidence says that the scenarios were not run. The
[Software Factory](../../../oms-knowledge-base/delivery/software-factory.md) needs this evidence before any later stage.

Adding the command `npm run test:stack` to `specs/config.json` is not enough, for three reasons:

- **Old code could pass.** The stack runs Docker images, and the images copy jars from `build/libs`. Neither is rebuilt
  by `./gradlew check`, so the scenarios would test whatever was built last.
- **The stack disturbs other tests.** `LoadGenerator.test.ts` in mission-control failed while the stack was running on
  the maintainer's laptop (a send 61 ms late, the limit is 50 ms) and passed with the stack stopped.
- **Memory is short.** The Docker VM has 4.7 GB. The scenarios failed to start with the whole stack up, and passed with
  only the services they need.

## What Changes

- `specs/config.json` has a module `stack`. `spec verify` runs it for every ticket that changes oms-contracts,
  oms-kafka-errors, oms-core, oms-exchange-simulator, oms-price-service or mission-control. Nobody has to add it to the
  ticket.
- The module builds the services from the code being verified, starts the ones the scenarios need, runs all scenarios,
  and stops what it started. A service that was already running with older code is replaced.
- A failing scenario, or a stack that does not start, fails `spec verify` with a message that says which. The scenarios
  are never skipped silently.
- The stack is up only after the tests of the other affected modules have ended.
- Such a ticket takes some minutes longer to verify. The design measures how many.

## Scope

### In scope

- The `stack` module, the command behind it, and its order against the other modules.
- An exception for `stack` in the check that every verify command also runs in CI (`ci-workflow.test.mjs`).
- The knowledge base and `specs/README.md`.

### Out of scope

- Running the scenarios in CI. It is an open decision on the Software Factory page.
- New scenarios, the simulator control API, fault injection and load runs.
- A database of its own for the scenarios. They use the local development database, as they do today.
- Loosening the limit in `LoadGenerator.test.ts`.
- A stack or a test that somebody starts outside `spec verify`, and mission-control tests in another worktree. They can
  still disturb each other.

## Acceptance Criteria

- **AC-1** — Given a ticket whose modules include any of oms-contracts, oms-kafka-errors, oms-core,
  oms-exchange-simulator, oms-price-service and mission-control, when `spec verify` plans its run, then `stack` is one of
  the modules; given a ticket with none of them, then it is not.
- **AC-2** — Given a scenario that fails, when `spec verify` runs, then it exits non-zero, `evidence/last-run.json`
  records `stack` as `fail`, and the log of `stack` names the scenario.
- **AC-3** — Given a service image that is older than the service's code, whether or not its container is running, when
  `stack` runs, then the scenarios run against a container built from the current code.
- **AC-4** — Given that Docker does not answer, a build fails, or a service does not become ready within its time limit,
  when `stack` runs, then it exits non-zero, names the cause or the service, and sends no command to the OMS.
- **AC-5** — Given some containers of the stack running and others stopped, when `stack` ends, whether it passed, failed
  or was interrupted with Ctrl-C, then the containers that it started are stopped, those that ran before are running, and
  no volume has been deleted.
- **AC-6** — Given one or more `spec verify` runs in the same checkout, when `stack` runs, then no command of
  mission-control or of a Gradle module runs at the same time; and two runs in different worktrees never run `stack` at
  the same time.
- **AC-7** — Given a passing result of `stack`, when `spec verify` runs again and neither the services, the scenarios nor
  `docker-compose.yml` changed, then the result is reused and no container is started; when one of them changed, then
  `stack` runs again.
- **AC-8** — Given only PostgreSQL running on the maintainer's laptop, when `spec verify` runs for a ticket with
  mission-control, then `LoadGenerator.test.ts` and all scenarios pass in the same run.

## Impact

| Area | Impact |
|---|---|
| Modules | mission-control, spec-tooling (`specs/config.json`, its tests), oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | No change to the schema. Each run leaves about eight finished orders in the local database, and oms-core applies the ticket's own Liquibase changelogs to it |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. Open tickets with one of the modules, now SPEC-0144, also get `stack` |
| Knowledge base | `delivery/software-factory.md`, `delivery/testing.md`, `delivery/ci-cd.md`, `delivery/spec-driven-development.md`, `tools/mission-control.md`, `log.md` |

## Open Questions

- [resolved] Which tickets run the scenarios? → assumption: those that change a service in the order flow, its contracts
  or its Kafka library, plus mission-control, which holds the scenarios. This is wider than first suggested (oms-core,
  oms-contracts and the simulator): a fault in the price service or in oms-kafka-errors reaches the same flow. A ticket
  that changes only the blotter, the UI or documents does not run them.
- [resolved] Who starts the stack? → assumption: `spec verify` does. Only then is it certain that the scenarios test the
  ticket's code, and that the stack is down while the timing test runs.
- [resolved] What happens when the stack cannot run? → assumption: `spec verify` fails. On a machine without Docker such
  a ticket cannot be closed. This already holds for oms-core, whose integration tests need Docker.
- [resolved] May a run replace a container the maintainer has running? → assumption: yes, when its image is older than the
  code. It is left running afterwards, with the new code.
- [resolved] May a run apply an unfinished ticket's changelog to the local database? → assumption: yes, as
  `docker compose up -d --build oms-core` does today. If that changelog is edited afterwards, oms-core refuses to start
  until the database is reset with `oms-core/scripts/reset-databases.mjs`. A run never resets it.
- [resolved] The CI check demands that every verify command also runs in CI. → assumption: `stack` becomes its second
  named exception, next to the integration tests of oms-core, until the decision about scenarios in CI is taken.
