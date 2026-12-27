# Proposal — SPEC-0120: Remove the architecture review leftovers (TD-17)

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

TD-17 in the [technical-debt register](../../../oms-knowledge-base/architecture/technical-debt/technical-debt-register.md)
lists leftovers of the August 2026 architecture review that SPEC-0117 re-verified.

**The generator still targets Spring Boot 3.** Every `spring` generator task runs with
`useSpringBoot3: "true"`: oms-contracts (models), oms-core (command and query interfaces),
oms-price-service and oms-ui (`MarketDataApi`). The project runs Spring Boot 4.1. Generator 7.24.0
in use has a `useSpringBoot4` option, and nothing records why Boot 3 output was chosen.

Regenerating every task with `useSpringBoot4: "true"` instead (a scratch run on 2026-12-11) gives
byte-identical sources in all four modules, except the `@Generated` timestamp. So the switch costs
nothing today, and it states the real target for the next generator upgrade.

**Test files ship in production jars.**
- `oms-core/src/main/resources/test.txt` holds sample orders in a command format (`newOrderTx`) that
  oms-core no longer accepts.
- `oms-streaming-service/src/main/resources/static/test.html` is served at `/test.html`. It opens
  the RSocket stream without a token, which the service refuses since SPEC-0105, and it loads scripts
  from unpkg.

Neither is referenced anywhere.

**Deprecated `buildDir`.** oms-core (`$buildDir`, three uses) and oms-ui (`project.buildDir`,
three uses) still use it. Gradle deprecates it in favour of `layout.buildDirectory`, which the
other modules already use.

The cost of doing nothing is small but real: misleading generator configuration, dead files in
artifacts, and an open debt item that keeps being re-verified.

## What Changes

- Every `spring` generator task sets `useSpringBoot4: "true"` instead of `useSpringBoot3`, in
  oms-contracts, oms-core, oms-price-service and oms-ui. The generated sources do not change.
- `oms-core/src/main/resources/test.txt` and `oms-streaming-service/src/main/resources/static/test.html`
  are deleted. `/test.html` on the streaming service answers 404.
- oms-core and oms-ui build with `layout.buildDirectory` and no use of `buildDir`.
- `./gradlew check` in oms-contracts fails if any of these comes back. It sits next to the
  existing `verifyContracts` check.
- TD-17 moves to the register's "Resolved since the reviews" section.

## Scope

### In scope

- The generator options and `buildDir` uses in the module `build.gradle` files.
- The two files, and the regression check.
- The technical-debt register and the knowledge-base log.
- oms-ui. TD-17 names three modules, but oms-ui has the same two leftovers (`useSpringBoot3` and
  `project.buildDir`). Closing TD-17 should not leave them behind.

### Out of scope

- Setting `useJackson3`. A scratch run shows it changes nothing either, but the models carry Lombok's
  `@Jacksonized`, which builds for Jackson 2 annotations. Jackson 3 reads those annotations
  (`com.fasterxml.jackson.annotation`), so they work today. Revisit with a generator upgrade.
- Upgrading the generator plugin (7.24.0) or Gradle.
- Other Gradle deprecations not named in TD-17.

## Acceptance Criteria

<!-- One criterion per bullet, numbered AC-1, AC-2, …, in the form
       - **AC-n** — Given <context>, when <action>, then <observable outcome>.
     Rules:
       * Objectively testable by an automated test, with no judgement needed.
       * Observable from outside the unit (API response, persisted state, event in order_events,
         message on a topic, metric, log line), not "the code uses X".
       * Cover the unhappy paths: invalid input, illegal state transition, duplicate delivery,
         concurrency conflict, where relevant.
       * Include non-functional criteria (latency, throughput, observability) when the change
         affects them, with a number and how it is measured. -->

- **AC-1** — Given the module build files, when `./gradlew check` runs in oms-contracts, then it
  fails if any of these holds:
  - a `build.gradle` of oms-contracts, oms-core, oms-price-service or oms-ui contains
    `useSpringBoot3`;
  - one of those files runs the `spring` generator without `useSpringBoot4: "true"`;
  - a module `build.gradle` uses `buildDir`.

  On this change's tree it passes.
- **AC-2** — Given the switch to `useSpringBoot4`, when oms-contracts, oms-core, oms-price-service
  and oms-ui run `./gradlew check`, then they pass. Their generated sources equal those of
  `useSpringBoot3` apart from the `@Generated` line.
- **AC-3** — Given the module trees, when the oms-contracts check runs, then it fails if a file named
  `test.*` exists under any module's `src/main/resources`. On this change's tree,
  `oms-core/src/main/resources/test.txt` and `oms-streaming-service/src/main/resources/static/test.html`
  do not exist.
- **AC-4** — Given the streaming service, when `GET /test.html` is requested, then it answers 404.
- **AC-5** — Given the technical-debt register, when it is read, then TD-17 is no longer an open row:
  it is listed under "Resolved since the reviews" with this ticket. `okf-check` reports 0 errors.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-price-service, oms-streaming-service, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none. Same specs; the generated code is unchanged |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. `/test.html` on the streaming service goes away; it could not stream anyway |
| Knowledge base | `architecture/technical-debt/technical-debt-register.md` (TD-17 resolved), `log.md` |

## Open Questions

- [resolved] Use Boot 4 output, or record why Boot 3 is right? → Boot 4. The scratch
  regeneration shows identical sources, so nothing argues for Boot 3.
- [resolved] Move the test files to `src/test`, or delete them? → assumption: delete. No test reads
  them, test.txt's format is obsolete, and test.html cannot authenticate. Git history keeps them.
- [resolved] Include oms-ui, which TD-17 does not name? → assumption: yes, for the same two
  leftovers. It is cheap and reversible.
