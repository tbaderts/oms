# Tasks — SPEC-0087: Use compact ULIDs for order and execution ids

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
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Write `OrderIdsTest` (ordering, timestamp, concurrency), then add `OrderIds` (monotonic ULID, `ULID` pattern) and make it green (AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/common/util/OrderIdsTest.java, oms-core/src/main/java/org/example/common/util/OrderIds.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.common.util.OrderIdsTest'` passes
- [x] **T-2** Write `AssignOrderIdTaskTest` (skips when an id is present, assigns a ULID when missing), then switch `AssignOrderIdTask` to `OrderIds.next()` (AC-1, AC-7)
  - files: oms-core/src/test/java/org/example/oms/service/command/tasks/AssignOrderIdTaskTest.java, oms-core/src/main/java/org/example/oms/service/command/tasks/AssignOrderIdTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.tasks.AssignOrderIdTaskTest'` passes
- [x] **T-3** Add `BuildMarketOrderTaskTest#marketOrderIdIsUlid`, then switch `BuildMarketOrderTask` to `OrderIds.next()` (AC-2)
  - files: oms-core/src/test/java/org/example/oms/service/place/BuildMarketOrderTaskTest.java, oms-core/src/main/java/org/example/oms/service/place/tasks/BuildMarketOrderTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.place.BuildMarketOrderTaskTest'` passes
- [x] **T-4** Write `OrderIdFormatIntegrationTest` (createAssignsUlidOrderId, placedMarketOrderGetsUlidId, laterOrderSortsAfterEarlier, legacyOrderIdKeepsWorking, suppliedOrderIdIsKept) against the changed tasks and make it green (AC-1, AC-2, AC-3, AC-6, AC-7)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderIdFormatIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.OrderIdFormatIntegrationTest'` passes
- [x] **T-5** Add the `io.github.jaspeen:ulid-java:0.2.0` dependency (excluding hibernate-core) to oms-exchange-simulator, per design D4 (AC-5)
  - files: oms-exchange-simulator/build.gradle
  - verify: `cd oms-exchange-simulator && ./gradlew compileJava` passes
- [x] **T-6** Write `ExecIdsTest#deterministicPerOrderAndFill`, then add `ExecIds.of(orderId, orderTime, fillNumber)` and make it green (AC-5)
  - files: oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExecIdsTest.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExecIds.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.ExecIdsTest'` passes
- [x] **T-7** Extend `ExchangeEngineTest#threeSlices_sendsThreeFillsWithDistinctExecIds` with the ULID-pattern and does-not-contain-orderId checks, then give `SimOrder` the order's `transactTime` and use `ExecIds.of` in `ExchangeEngine` (AC-5)
  - files: oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExchangeEngineTest.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/SimOrder.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.*'` passes
- [x] **T-8** Run both modules' full checks to catch fixtures or tests that assumed `ORD-` or `-Fn` ids (AC-5, AC-6)
  - files: (fixes only where a test fails)
  - verify: `cd oms-core && ./gradlew check` and `cd oms-exchange-simulator && ./gradlew check` both pass
- [x] **T-9** Update the knowledge base: the `order.md` Identity row (ULID, legacy `ORD-` kept, opaque) and the `execution.md` `execId` row (deterministic simulator ULIDs, venue ids kept as sent)
  - files: oms-knowledge-base/domain/model/order.md, oms-knowledge-base/domain/model/execution.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors
- [x] **T-10** Run spec verify
  - files: specs/changes/SPEC-0087-use-compact-ulids-for-order-and-executio/
  - verify: `node specs/tools/spec.mjs verify SPEC-0087` exits 0

## Notes

- T-1 must precede T-2 and T-3, which call `OrderIds`. T-5 must precede T-6, which uses `ULID`.
- T-4 is written after the unit slices because the integration test needs the real pipeline. Its
  AC-6 and AC-7 cases pass even before T-2 and would only catch a regression.
