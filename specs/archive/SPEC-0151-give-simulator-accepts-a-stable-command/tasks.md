# Tasks — SPEC-0151: Give simulator accepts a stable command id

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

- [x] **T-1** Extend the tests' `RecordingSink` to record the `commandId` of an accept and a fill, add the parameter `String commandId` as the last one of `CommandSink.accept` and `CommandSink.fill`, and make `ExchangeEngine` and `CommandGateway` compile by passing `null` for now. No behaviour changes (AC-1, AC-3)
  - files: oms-exchange-simulator/src/main/java/org/example/simulator/engine/CommandSink.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java, oms-exchange-simulator/src/main/java/org/example/simulator/kafka/CommandGateway.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/RecordingSink.java
  - verify: `cd oms-exchange-simulator && ./gradlew test` passes with the existing tests unchanged
- [x] **T-2** Write `ExchangeEngineTest#acceptCarriesAnIdDerivedFromTheOrderEvent`, `#acceptIdsDifferPerOrderAndPerEvent` and `#acceptWithoutAnEventIdHasNoDerivedId` failing, and extend `#commandIdsAreDeterministicPerAnswer` to expect the accepts' ids after `engine.shutdown()` and a new engine. Then make the engine pass `commandId(order.orderId, "ACK", message)` to the accept (AC-1, AC-2, AC-5, AC-6)
  - files: oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExchangeEngineTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.ExchangeEngineTest'` passes
- [x] **T-3** Write `ExchangeEngineTest#fillCarriesAnIdDerivedFromItsExecId` failing and extend `#threeSlices_sendsThreeFillsWithDistinctExecIds` to expect three different command ids. Then add the private static `fillCommandId(execId)` returning `"FILL-" + execId` and pass it to every fill (AC-3)
  - files: oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExchangeEngineTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.ExchangeEngineTest'` passes
- [x] **T-4** Write `ExchangeEngineTest#derivedIdsFitTheCommandIdLimit`: an order id of 36 characters and event id `Long.MAX_VALUE` give an accept id and a fill id of at most 64 characters (AC-4)
  - files: oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExchangeEngineTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.ExchangeEngineTest'` passes
- [x] **T-5** Write `CommandGatewayTest#acceptAndFillCarryTheGivenCommandId` failing, then make `CommandGateway.accept` and `fill` build their header with `headers.build(cause, commandId)`. Correct the comments of `CommandSink` and `CommandHeaders`, which say that only lifecycle answers carry a derived id; `CommandHeaders` gets no code change (AC-1, AC-3, AC-5)
  - files: oms-exchange-simulator/src/main/java/org/example/simulator/kafka/CommandGateway.java, oms-exchange-simulator/src/main/java/org/example/simulator/kafka/CommandHeaders.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/CommandSink.java, oms-exchange-simulator/src/test/java/org/example/simulator/kafka/CommandGatewayTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.kafka.*'` passes, including `CommandHeadersTest#answerWithoutItsOwnId_getsAFreshUuidAndTheCause`
- [x] **T-6** Run the two oms-core test classes that prove a repeated accept is acknowledged, unchanged, and note the result for the verification (AC-7)
  - files: none
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.lifecycle.OrderLifecycleCommandProcessorTest' --tests 'org.example.oms.config.CommandListenerTest'` passes, and `git status --porcelain oms-core` shows no change by this ticket
- [x] **T-7** Update the knowledge base: the derived ids of the accept (`<orderId>-ACK-<eventId>`) and the fill (`FILL-<execId>`) and what a replay after a restart now does in `architecture/context/exchange-simulator.md`; the sentence on derived ids in `capabilities/exchange-simulation.md`; one entry in `log.md` (AC-1, AC-3)
  - files: oms-knowledge-base/architecture/context/exchange-simulator.md, oms-knowledge-base/capabilities/exchange-simulation.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 and both pages name `FILL-`
- [x] **T-8** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0151` exits 0 (in a worktree: with `--base origin/main`)

## Notes

- This ticket is a pilot ticket of SPEC-0159: it is implemented in the worktree `../oms-151`, not in
  the main checkout, once SPEC-0159's T-5 has created it.
- Implemented on `main` in the main checkout after all: the maintainer asked for every ticket to be
  committed to `main`, and SPEC-0159's worktree pilot has not started.
- T-5 also changes `ExchangeSimulatorKafkaIntegrationTest#unackOrder_producesAckThenSingleFill`, which
  asserted a random UUID on the accept and the fill. It now asserts the two derived ids.
- T-7 also corrects four pages that described the fresh id of the accept: `target-architecture.md`,
  `kafka-messaging.md`, `observability.md` and `order-acceptance.md`.
- T-1 changes the interface without behaviour so that T-2 to T-5 each have one red-to-green cycle.
