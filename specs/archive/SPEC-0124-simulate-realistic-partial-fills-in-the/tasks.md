# Tasks — SPEC-0124: Simulate realistic partial fills in the exchange simulator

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

- [x] **T-1** Add the fill model settings with validation: `FillModel` enum, `SimulatorProperties.fillModel` and nested `RandomFills` with defaults; write `SimulatorPropertiesTest` first; keep `TestProperties.of` signature and add an overload (AC-9)
  - files: oms-exchange-simulator/src/main/java/org/example/simulator/config/SimulatorProperties.java, oms-exchange-simulator/src/main/java/org/example/simulator/config/FillModel.java, oms-exchange-simulator/src/test/java/org/example/simulator/config/SimulatorPropertiesTest.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/TestProperties.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.config.SimulatorPropertiesTest'` passes
- [x] **T-2** Carry the limit price and side on `Evaluation`, set by `OrderEvaluator` (AC-4)
  - files: oms-exchange-simulator/src/main/java/org/example/simulator/engine/Evaluation.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/OrderEvaluator.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/OrderEvaluatorTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.OrderEvaluatorTest'` passes
- [x] **T-3** Add `FillPlanner`, `PlannedFill` and `FixedFillPlanner` (FillSlicer slices at the evaluation price, gaps 0, d, d…); write `FixedFillPlannerTest` first (AC-8)
  - files: oms-exchange-simulator/src/main/java/org/example/simulator/engine/FillPlanner.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/PlannedFill.java, oms-exchange-simulator/src/main/java/org/example/simulator/engine/FixedFillPlanner.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/FixedFillPlannerTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.FixedFillPlannerTest'` passes
- [x] **T-4** Add `RandomFillPlanner` (count, round-lot cuts, tick-offset prices clamped to the limit, gaps, seed); write `RandomFillPlannerTest` first (AC-1, AC-2, AC-3, AC-4)
  - files: oms-exchange-simulator/src/main/java/org/example/simulator/engine/RandomFillPlanner.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/RandomFillPlannerTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.RandomFillPlannerTest'` passes
- [x] **T-5** Execute plans in `ExchangeEngine` by chaining fills (`FillPlanner.of(properties)`, plan log line); `RecordingSink` records fill times; write `ExchangeEngineRandomFillTest` first; the existing engine tests stay green (AC-1, AC-5, AC-6, AC-7, AC-8)
  - files: oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/ExchangeEngineRandomFillTest.java, oms-exchange-simulator/src/test/java/org/example/simulator/engine/RecordingSink.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.engine.*'` passes
- [x] **T-6** Wire the settings: `application.yml` (`fill-model: ${SIMULATOR_FILL_MODEL:fixed}`, `random-fills.*` with env vars) and `docker-compose.yml` (`SIMULATOR_FILL_MODEL: ${SIMULATOR_FILL_MODEL:-random}`); write `FillModelConfigTest` first (AC-10)
  - files: oms-exchange-simulator/src/main/resources/application.yml, docker-compose.yml, oms-exchange-simulator/src/test/java/org/example/simulator/config/FillModelConfigTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.config.FillModelConfigTest'` passes
- [x] **T-7** Update the docs: exchange-simulation capability, FR-028, new FR-058, simulator context page, mission-control load-suite note, simulator README
  - files: oms-knowledge-base/capabilities/exchange-simulation.md, oms-knowledge-base/capabilities/functional-requirements/FR-028-slice-fills.md, oms-knowledge-base/capabilities/functional-requirements/FR-058-simulate-exchange-like-fills.md, oms-knowledge-base/capabilities/functional-requirements/index.md, oms-knowledge-base/architecture/context/exchange-simulator.md, oms-knowledge-base/tools/mission-control.md, oms-exchange-simulator/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors
- [x] **T-8** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0124` exits 0

## Notes

- Reopened from verify for an independent-review finding. Random-model prices could leave the cent
  grid across 1.00. Fixed test-first in `RandomFillPlanner` (T-4 scope), with the new test
  `RandomFillPlannerTest#pricesStayOnTheGridAcrossTheOneDollarTickBoundary`. T-8 was re-run
  afterwards.
