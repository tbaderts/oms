# Tasks — SPEC-0023: Fan out client cancel and replace to children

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

- [x] **T-1** Contracts: `OrderReplaceRequestCmd` and `OrderReplaceCmd` (OpenAPI 3.6.0, Avro), `pendingOrderQty`/`pendingPrice` on `OrderMessage` and `OrderDto`, six `OrderEventType` values (query 2.10.0); update the contract tests and generate the two compatibility baselines; regenerate (AC-6, AC-7, AC-10, AC-13)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml, oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts/src/main/avro/OrderReplaceRequestCmd.avsc, oms-contracts/src/main/avro/OrderReplaceCmd.avsc, oms-contracts/src/main/avro/OrderMessage.avsc, oms-contracts/src/test/java/org/example/common/contracts/CommandBaseContractTest.java, oms-contracts/src/test/java/org/example/common/contracts/CommandSchemaTest.java, oms-contracts/src/test/java/org/example/common/contracts/OrderEventContractTest.java, oms-contracts/src/test/java/org/example/common/contracts/registry/SchemaRegistrarTest.java, oms-contracts/src/test/resources/compat/commands/OrderReplaceRequestCmd.json, oms-contracts/src/test/resources/compat/commands/OrderReplaceCmd.json
  - verify: `cd oms-contracts && ./gradlew clean build` passes and `cd oms-core && ./gradlew openApiGenerateCmd openApiGenerateQuery compileJava` passes
- [x] **T-2** Changelog `024-pending-replace.yaml` and `Order.pendingOrderQty`/`pendingPrice`; mappers (`OrderMessageMapper` sets them, `OrderMapper` ignores them); migration test first (AC-13)
  - files: oms-core/src/main/resources/db/changelog/024-pending-replace.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/main/java/org/example/common/model/Order.java, oms-core/src/main/java/org/example/oms/mapper/OrderMessageMapper.java, oms-core/src/main/java/org/example/oms/mapper/OrderMapper.java, oms-core/src/test/java/org/example/oms/integration/LiquibaseMigrationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-3** Cancel-state PMOD transitions and the six `Event` values; unit tests first (AC-7, AC-9, AC-10)
  - files: oms-core/src/test/java/org/example/common/state/CancelStateMachineConfigTest.java, oms-core/src/main/java/org/example/common/state/CancelStateMachineConfig.java, oms-core/src/main/java/org/example/oms/model/Event.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.common.state.*'` passes
- [x] **T-4** Market order replace: `MarketOrderReplaceIntegrationTest` (request, confirm, refusal below filled, refusal via cancel reject) first; then the `LifecycleAction`s REPLACE_REQUEST, REPLACE, REPLACE_REJECT, the processor mapping, validation, apply, and the `CommandListener` mapping (AC-10, AC-13)
  - files: oms-core/src/test/java/org/example/oms/integration/MarketOrderReplaceIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/lifecycle/LifecycleAction.java, oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/lifecycle/ReplaceValues.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ApplyLifecycleActionTask.java, oms-core/src/main/java/org/example/oms/config/CommandListener.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.MarketOrderReplaceIntegrationTest' --tests 'org.example.oms.service.lifecycle.*'` passes
- [x] **T-5** Ripple and resolution: `ParentEffectsTest` rows and `PendingRequestResolverTest` first; `ParentEffects` (childAfter, `CXL_REJ`, `REPLACE`, `REPLACE_REJ`), `PendingRequestResolver`, the resolver called from `RippleToParentTask`, the appender overload without `command_id`, repository queries (AC-2, AC-3, AC-4, AC-8, AC-9, AC-11)
  - files: oms-core/src/test/java/org/example/oms/service/tree/ParentEffectsTest.java, oms-core/src/test/java/org/example/oms/service/tree/PendingRequestResolverTest.java, oms-core/src/main/java/org/example/oms/service/tree/ParentEffects.java, oms-core/src/main/java/org/example/oms/service/tree/PendingRequestResolver.java, oms-core/src/main/java/org/example/oms/service/tree/RippleToParentTask.java, oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/main/java/org/example/oms/repository/OrderRepository.java, oms-core/src/main/java/org/example/oms/repository/OrderEventRepository.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.tree.*' --tests 'org.example.oms.service.OrderEventAppenderTest'` passes
- [x] **T-6** Cancel fan-out: `ClientCancelFanOutIntegrationTest` (AC-1 to AC-5, causes and replay) first; then the CLI cancel branch in `ValidateLifecycleActionTask` and `FanOutToChildrenTask` in the lifecycle pipeline (AC-1, AC-2, AC-3, AC-4, AC-5, AC-13)
  - files: oms-core/src/test/java/org/example/oms/integration/ClientCancelFanOutIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/AbstractOrderTreeIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/tree/FanOutToChildrenTask.java, oms-core/src/main/java/org/example/oms/service/tree/FanOut.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java, oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java, oms-core/src/test/java/org/example/oms/integration/ClientOrderIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ClientCancelFanOutIntegrationTest' --tests 'org.example.oms.integration.ClientOrderIntegrationTest' --tests 'org.example.oms.service.lifecycle.*'` passes
- [x] **T-7** Client replace: `ClientReplaceIntegrationTest` (AC-6 to AC-9, pending values visible) first; then REPLACE_CLIENT, the CLI replace rules, the price fan-out, and placed market order replace within the client's unplaced with reservation in `ValidatePlacementTask` (AC-6, AC-7, AC-8, AC-9, AC-11, AC-13)
  - files: oms-core/src/test/java/org/example/oms/integration/ClientReplaceIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/MarketOrderReplaceIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ApplyLifecycleActionTask.java, oms-core/src/main/java/org/example/oms/service/lifecycle/LifecycleAction.java, oms-core/src/main/java/org/example/oms/service/tree/FanOutToChildrenTask.java, oms-core/src/main/java/org/example/oms/service/place/tasks/ValidatePlacementTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ClientReplaceIntegrationTest' --tests 'org.example.oms.integration.MarketOrderReplaceIntegrationTest' --tests 'org.example.oms.integration.OrderPlaceIntegrationTest'` passes
- [x] **T-8** Concurrency: `TreeRequestConcurrencyIntegrationTest` (answers and a fill at once resolve once) (AC-12)
  - files: oms-core/src/test/java/org/example/oms/integration/TreeRequestConcurrencyIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.TreeRequestConcurrencyIntegrationTest'` passes
- [x] **T-9** Simulator replace: `ExchangeEngineReplaceTest` first; then `ExchangeEngine.replaceRequest`, `CommandSink.replace`, `KafkaCommandSink`, metrics (AC-1, AC-10)
  - files: oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExchangeEngineReplaceTest.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/RecordingSink.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/CommandSink.java, oms-exchange-simulator/src/main/java/org/example/simulator/kafka/KafkaCommandSink.java, oms-exchange-simulator/src/main/java/org/example/simulator/metrics/SimulatorMetrics.java
  - verify: `cd oms-exchange-simulator && ./gradlew test` passes
- [x] **T-10** Knowledge base: the pages listed in the design (no AC; P-19)
  - files: oms-knowledge-base/domain/concepts/order-replace.md, oms-knowledge-base/capabilities/order-replace.md, oms-knowledge-base/capabilities/order-cancellation.md, oms-knowledge-base/capabilities/order-capture.md, oms-knowledge-base/domain/model/order-state.md, oms-knowledge-base/domain/model/order-event.md, oms-knowledge-base/domain/model/order.md, oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/domain/interfaces/message-api.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/architecture/context/exchange-simulator.md, oms-knowledge-base/architecture/concepts/target-architecture.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors and `node --test tools/okf-check/test/*.test.mjs` passes
- [x] **T-12** Guards (D8, D9, D10, D13): tests first in `ClientCancelFanOutIntegrationTest` (`#placementWhilePendingIsRefused`, `#fanOutRefusedWhileChildRequestPending`), `ClientReplaceIntegrationTest` (`#requestWhilePriceReplacePendingIsRefused`, `#decreaseCountsPendingIncreases`) and `MarketOrderReplaceIntegrationTest#priceOnUnpricedTypeIsRefused`; then the refusals in `ValidatePlacementTask` and `ValidateLifecycleActionTask` (AC-1, AC-5, AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/ClientCancelFanOutIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ClientReplaceIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/MarketOrderReplaceIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/place/tasks/ValidatePlacementTask.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java, oms-core/src/main/java/org/example/oms/repository/OrderRepository.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ClientCancelFanOutIntegrationTest' --tests 'org.example.oms.integration.ClientReplaceIntegrationTest' --tests 'org.example.oms.integration.MarketOrderReplaceIntegrationTest' --tests 'org.example.oms.integration.OrderPlaceIntegrationTest' --tests 'org.example.oms.service.lifecycle.*'` passes
- [x] **T-13** Resolution (D11, D12, D14): tests first (`ClientCancelFanOutIntegrationTest#closeOfLastPendingChildResolves`, `ClientReplaceIntegrationTest#filledChildsLateRefusalDoesNotDecide`, AC-4's "no open child pending", `PendingRequestResolverTest` cases); then `RippleToParentTask` resolving without a parent effect, the open-child refusal query, and the machine checks in `FanOutToChildrenTask`, `PendingRequestResolver` and validation (AC-2, AC-4, AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/ClientCancelFanOutIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ClientReplaceIntegrationTest.java, oms-core/src/test/java/org/example/oms/service/tree/PendingRequestResolverTest.java, oms-core/src/main/java/org/example/oms/service/tree/RippleToParentTask.java, oms-core/src/main/java/org/example/oms/service/tree/PendingRequestResolver.java, oms-core/src/main/java/org/example/oms/service/tree/FanOutToChildrenTask.java, oms-core/src/main/java/org/example/oms/repository/OrderRepository.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.tree.*' --tests 'org.example.oms.integration.ClientCancelFanOutIntegrationTest' --tests 'org.example.oms.integration.ClientReplaceIntegrationTest' --tests 'org.example.oms.integration.TreeRequestConcurrencyIntegrationTest' --tests 'org.example.oms.service.lifecycle.*'` passes
- [x] **T-14** Test gaps from the review: the simulator's open-but-below-filled refusal, `CommandListenerTest` for the two Avro replace commands, replay comparing quantities and pending values (AC-10, AC-13)
  - files: oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExchangeEngineReplaceTest.java, oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java, oms-core/src/test/java/org/example/oms/integration/ClientCancelFanOutIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ClientReplaceIntegrationTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test` and `cd oms-core && ./gradlew test --tests 'org.example.oms.config.CommandListenerTest' --tests 'org.example.oms.integration.ClientCancelFanOutIntegrationTest' --tests 'org.example.oms.integration.ClientReplaceIntegrationTest'` pass
- [x] **T-15** Knowledge base for D8–D13: the guards and resolution rules on the capability and order-state pages (no AC; P-19)
  - files: oms-knowledge-base/capabilities/order-cancellation.md, oms-knowledge-base/capabilities/order-replace.md, oms-knowledge-base/capabilities/order-capture.md, oms-knowledge-base/domain/model/order-state.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors and `node --test tools/okf-check/test/*.test.mjs` passes
- [x] **T-16** Second review round: tests first (`ClientReplaceIntegrationTest#marketOrderRequestWhileClientPendingIsRefused`, `#priceFanOutSkipsUnpricedMarketOrders`, `MarketOrderReplaceIntegrationTest#confirmBelowFilledIsRefused`, a non-racing wait in `ExchangeEngineReplaceTest`); then refuse a market order's own cancel or replace while its client is PCXL or PMOD (design §6), leave unpriced market orders out of a price fan-out (D13), and guard the venue's confirm (D14) (AC-5, AC-7, AC-10)
  - files: oms-core/src/test/java/org/example/oms/integration/ClientReplaceIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/MarketOrderReplaceIntegrationTest.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExchangeEngineReplaceTest.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java, oms-core/src/main/java/org/example/oms/service/tree/FanOutToChildrenTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.Client*' --tests 'org.example.oms.integration.MarketOrderReplaceIntegrationTest' --tests 'org.example.oms.integration.TreeRequestConcurrencyIntegrationTest' --tests 'org.example.oms.service.lifecycle.*' --tests 'org.example.oms.service.tree.*'` and `cd oms-exchange-simulator && ./gradlew test` pass
- [x] **T-11** Run spec verify (all ACs)
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0023` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
- **T-4 wrote the whole `ValidateLifecycleActionTask` change.** That includes the client branches,
  which mark cancel and price fan-out and turn other client replaces into REPLACE_CLIENT. They are one
  method, so they were not split over three tasks. T-6 and T-7 write their tests first and prove
  those branches; T-4's tests prove the market order rules.
- **T-4 changed one existing test on purpose.** `ValidateLifecycleActionTaskTest`'s "previous rule"
  allows a cancel reject on an order in PMOD: it is now the venue refusing the replace (design §2).
- **A venue cancels an unacknowledged market order by acknowledging it first.** The order state
  machine has no UNACK → CXL, and this ticket does not add one, so the tree tests acknowledge M2 before
  the venue cancels it (`venueCancelAfterAck`). The simulator acknowledges on arrival anyway.
- **T-6 superseded one SPEC-0022 test.** `ClientOrderIntegrationTest#cancelRequestRefusedWithOpenChild`
  became `cancelRequestWithOpenChildFansOut`, since AC-1 replaces that refusal with fan-out.
- **T-9: the Kafka sink is `CommandGateway`.** The task named `KafkaCommandSink`, which does not exist;
  `CommandGateway` is the `CommandSink` over Kafka and gained `replace`. A replace request for an order
  the venue doesn't know is refused as "Unknown order", as a cancel request is. A fill scheduled before a
  replace is capped at the new open quantity, so the venue never fills beyond `leavesQty` (design §5).
- **T-10 touched four pages beyond the design's list.** `UC-017`, `FR-036` and the two indexes said
  replace was planned, and `FR-029` describes the simulator's answers; leaving them would contradict
  the updated pages. `OrderCancelRejectCmd` stays with Order Cancellation only (one capability per
  command, checked by the okf tests). The query contract's `causedByOrderId` description now names
  the downward requests too (documentation only, within 2.10.0).
- **T-16 came from the second review round.** A desk cancel of a PMOD market order during the
  client's price replace could resolve the client early. Design §6 already said a child's own
  requests are refused while its client is pending, but the code did not enforce it; it does now,
  and §6 says how. Also: unpriced market orders are left out of a price fan-out (D13), and the venue's
  confirm is refused when fills since the request overtook the pending quantity (D14). A CLOSE of an
  open market order still returns no quantity to its client (SPEC-0022 behaviour): follow-up.
