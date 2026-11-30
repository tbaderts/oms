# Tasks — SPEC-0022: Model market order legs with upward rippling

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

- [x] **T-1** Contracts: `Leg`, `leg` on the command `Order`, `OrderPlaceCmd` (REST mapping, 404 response), `OrderEventDto` tree fields, four `OrderEventType` values, `OrderPlaceCmd.avsc`, `leg` on `Order.avsc`, `leg`/`placeQty` on `OrderMessage.avsc`; regenerate (AC-1, AC-3, AC-11)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml, oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts/src/main/avro/OrderPlaceCmd.avsc, oms-contracts/src/main/avro/Order.avsc, oms-contracts/src/main/avro/OrderMessage.avsc
  - verify: `cd oms-contracts && ./gradlew clean build` passes and `cd oms-core && ./gradlew openApiGenerateCmd openApiGenerateQuery compileJava` passes
- [x] **T-2** Changelog `023-order-trees.yaml` (event columns and index, backfill on the primary) and `OrderEvent` fields; `OrderTreeMigrationIntegrationTest` first (AC-2, AC-11)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderTreeMigrationIntegrationTest.java, oms-core/src/main/resources/db/changelog/023-order-trees.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/main/java/org/example/oms/model/OrderEvent.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.OrderTreeMigrationIntegrationTest' --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-3** Client state configuration: `OrderStateMachinesTest#clientAndMarketConfigurations` first, then `OrderStateMachineConfig.createClient` and leg selection in `OrderStateMachines` (AC-1, AC-10)
  - files: oms-core/src/test/java/org/example/common/state/OrderStateMachinesTest.java, oms-core/src/main/java/org/example/common/state/OrderStateMachineConfig.java, oms-core/src/main/java/org/example/common/state/OrderStateMachines.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.common.state.*'` passes
- [x] **T-4** Appender: `root_order_id` on every event, `Cause` overload for `caused_by_*`, `OrderEventDtoMapper` fields; new `Event` values; extend `OrderEventQueryIntegrationTest`'s contracted properties first (AC-11)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderEventQueryIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/main/java/org/example/oms/service/Cause.java, oms-core/src/main/java/org/example/oms/model/Event.java, oms-core/src/main/java/org/example/oms/mapper/OrderEventDtoMapper.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.OrderEventQueryIntegrationTest' --tests 'org.example.oms.service.OrderEventAppenderTest'` passes
- [x] **T-5** Legs on create: `ClientOrderIntegrationTest#createsLiveClientOrderThatStaysInTheOms` and `#defaultCreateIsStandaloneMarketOrder` first; then `OrderMapper` leg, `AssignOrderIdTask` defaults, `ValidateOrderTask` CLI-parent refusal, `SetOrderStateTask` leg branch, `OrderMessageMapper` leg/placeQty (AC-1, AC-2)
  - files: oms-core/src/test/java/org/example/oms/integration/ClientOrderIntegrationTest.java, oms-core/src/main/java/org/example/oms/mapper/OrderMapper.java, oms-core/src/main/java/org/example/oms/service/command/tasks/AssignOrderIdTask.java, oms-core/src/main/java/org/example/oms/service/command/tasks/ValidateOrderTask.java, oms-core/src/main/java/org/example/oms/service/command/tasks/SetOrderStateTask.java, oms-core/src/main/java/org/example/oms/mapper/OrderMessageMapper.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ClientOrderIntegrationTest'` passes
- [x] **T-6** Root-first lock: `TreeLock` (unit test first), repository finders, used by `LoadOrderTask` (with ORIGINAL) and `ExecutionCommandProcessor` (AC-10)
  - files: oms-core/src/test/java/org/example/oms/service/tree/TreeLockTest.java, oms-core/src/main/java/org/example/oms/service/tree/TreeLock.java, oms-core/src/main/java/org/example/oms/repository/OrderRepository.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/LoadOrderTask.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.tree.TreeLockTest' --tests 'org.example.oms.integration.OrderLifecycleIntegrationTest' --tests 'org.example.oms.integration.OrderVersionIntegrationTest'` passes
- [x] **T-7** `OrderPlaceCmd`: `BuildMarketOrderTaskTest` and `OrderPlaceIntegrationTest` first; then the processor, `PlaceOrderTask`, `ValidatePlacementTask`, `BuildMarketOrderTask`, `RecordPlacementTask`, dispatcher branch, `Refused.notFound` → 404, `CommandListener` mapping (AC-3, AC-4, AC-5)
  - files: oms-core/src/test/java/org/example/oms/service/place/BuildMarketOrderTaskTest.java, oms-core/src/test/java/org/example/oms/integration/OrderPlaceIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/place/OrderPlaceCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/place/tasks/PlaceOrderTask.java, oms-core/src/main/java/org/example/oms/service/place/tasks/ValidatePlacementTask.java, oms-core/src/main/java/org/example/oms/service/place/tasks/BuildMarketOrderTask.java, oms-core/src/main/java/org/example/oms/service/place/tasks/RecordPlacementTask.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatch.java, oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/main/java/org/example/oms/config/CommandListener.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.place.*' --tests 'org.example.oms.integration.OrderPlaceIntegrationTest'` passes
- [x] **T-14** `avgPx` on orders (design D11): `OrderDto.avgPx` and `OrderMessage.avgPx` in the contracts; `orders.avg_px` column and backfill in changelog 023 (unreleased); `Order.avgPx`; `UpdateOrderTask` sets it on every fill; migration test and a fill test assert it first (AC-6)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts/src/main/avro/OrderMessage.avsc, oms-core/src/main/resources/db/changelog/023-order-trees.yaml, oms-core/src/main/java/org/example/common/model/Order.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/UpdateOrderTask.java, oms-core/src/main/java/org/example/oms/mapper/OrderMessageMapper.java, oms-core/src/test/java/org/example/oms/integration/OrderTreeMigrationIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ClientOrderIntegrationTest.java
  - verify: `cd oms-contracts && ./gradlew clean build` passes and `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.OrderTreeMigrationIntegrationTest' --tests 'org.example.oms.integration.ClientOrderIntegrationTest'` passes
- [x] **T-8** Ripple: `ParentEffectsTest` first; `ParentEffects`, `RippleToParentTask` in both pipelines, `ExecutionRepository.sumNotionalByRootOrderId`; `OrderTreeRippleIntegrationTest` (AC-6, AC-7, AC-8, AC-11)
  - files: oms-core/src/test/java/org/example/oms/service/tree/ParentEffectsTest.java, oms-core/src/test/java/org/example/oms/integration/OrderTreeRippleIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/tree/ParentEffects.java, oms-core/src/main/java/org/example/oms/service/tree/RippleToParentTask.java, oms-core/src/main/java/org/example/oms/repository/ExecutionRepository.java, oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.tree.*' --tests 'org.example.oms.integration.OrderTreeRippleIntegrationTest'` passes
- [x] **T-9** Client-order refusals and immediate client cancel: `ClientOrderIntegrationTest` refusal and cancel tests first; `ValidateLifecycleActionTask`, `ValidateExecutionTask`, `LifecycleAction.CANCEL_CLIENT`, `OrderRepository.existsOpenChild` (AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/ClientOrderIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java, oms-core/src/main/java/org/example/oms/service/lifecycle/LifecycleAction.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/ValidateExecutionTask.java, oms-core/src/main/java/org/example/oms/repository/OrderRepository.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ClientOrderIntegrationTest'` passes
- [x] **T-10** Concurrency: `OrderTreeConcurrencyIntegrationTest` (concurrent placements, concurrent child fills) (AC-10)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderTreeConcurrencyIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.OrderTreeConcurrencyIntegrationTest'` passes
- [x] **T-11** Simulator works `MKT` orders only: `ExchangeEngineLegTest` first, then the filter in `ExchangeEngine.handle` (AC-1, AC-12)
  - files: oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExchangeEngineLegTest.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.*'` passes
- [x] **T-12** Knowledge base: the pages listed in the design (no AC; P-19)
  - files: oms-knowledge-base/domain/concepts/order-grouping.md, oms-knowledge-base/capabilities/order-grouping.md, oms-knowledge-base/domain/concepts/order-quantity-calculations.md, oms-knowledge-base/framework/state-machine.md, oms-knowledge-base/domain/model/order.md, oms-knowledge-base/domain/model/order-event.md, oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/domain/interfaces/message-api.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/architecture/context/exchange-simulator.md, oms-knowledge-base/architecture/concepts/target-architecture.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors and `node --test tools/okf-check/test/*.test.mjs` passes
- [x] **T-15** Review fixes D13–D17, tests first. End of day through `EndOfDayService.run` keeps the expired client's `leavesQty` 0. Placement refusals answer Problem+JSON. Duplicate placement detected before validation. `clOrdId` suffix skips taken ids. MARKET override drops the price. Strengthened tests: replay vs row, `OrderExecution` topic, cancel after a cancel request, non-positive quantity unchanged (AC-4, AC-5, AC-6, AC-8, AC-11)
  - files: oms-core/src/main/java/org/example/oms/service/tree/RippleToParentTask.java, oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java, oms-core/src/main/java/org/example/oms/api/CommandRefusedException.java, oms-core/src/main/java/org/example/oms/service/place/OrderPlaceCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/place/tasks/BuildMarketOrderTask.java, oms-contracts/src/main/openapi/oms-cmd-api.yml, oms-core/src/test/java/org/example/oms/integration/OrderPlaceIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OrderTreeRippleIntegrationTest.java, oms-core/src/test/java/org/example/oms/service/place/BuildMarketOrderTaskTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.place.*' --tests 'org.example.oms.integration.OrderPlaceIntegrationTest' --tests 'org.example.oms.integration.OrderTreeRippleIntegrationTest' --tests 'org.example.oms.api.*'` passes
- [x] **T-13** Run spec verify (all ACs)
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0022` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
- **T-14 added during implementation (2026-11-30).** Implementing T-7 showed that orders have no
  `avgPx` (only executions carry one), while design §4 and AC-6 store the client order's. The ticket
  went back to design (D11), and T-14 adds `orders.avg_px` before the ripple (T-8) uses it. It edits
  changelog 023, which T-2 created and which has not been released or applied outside throwaway test
  databases.
- **T-15 added after the independent review (2026-11-30).** The spec-reviewer found:
  - a finished client order reopened by its market orders' ripple;
  - AC-4's Problem+JSON not delivered;
  - duplicate placements answered as refusals;
  - a `clOrdId` suffix that could collide;
  - a price copied onto a MARKET override;
  - four tests that asserted their AC only in part.

  Design D13–D17 records the fixes. The first verify run was stopped as stale.
