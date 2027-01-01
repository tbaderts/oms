# Tasks — SPEC-0200: Add a control API to the exchange simulator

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
> - [x] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Write the control API contract and generate its models, test first (AC-6)
  - files: oms-contracts/src/main/openapi/oms-simulator-api.yml, oms-contracts/build.gradle, oms-contracts/src/test/java/org/omslab/common/contracts/VenueInstructionContractTest.java
  - verify: `cd oms-contracts && ./gradlew test --tests '*VenueInstructionContractTest'` passes
- [x] **T-2** Let the engine take an instruction for one order and reject it with the given reason, test first; refuse one for a received order; count and log its use (AC-1, AC-5, AC-6, AC-8)
  - files: oms-exchange-simulator engine/PendingInstructions.java, engine/ExchangeEngine.java, engine/SimOrder.java, metrics/SimulatorMetrics.java, engine/ExchangeEngineInstructionTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*ExchangeEngine*'` passes
- [x] **T-3** Fill only the instructed quantity and cancel the rest when told, test first (AC-2, AC-3)
  - files: engine/ExchangeEngine.java, engine/ExchangeEngineInstructionTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*ExchangeEngine*'` passes
- [x] **T-4** Delay the answer, hold what arrives meanwhile, and stay silent when the OMS has finished the order, test first (AC-4, AC-5)
  - files: engine/ExchangeEngine.java, engine/SimOrder.java, engine/ExchangeEngineInstructionTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*ExchangeEngine*'` passes
- [x] **T-5** Serve the API: generated interface, controller, rules between fields, Problem+JSON, test first (AC-6)
  - files: oms-exchange-simulator/build.gradle, api/VenueInstructionController.java, api/VenueInstructionExceptionHandler.java, api/VenueInstructionControllerTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*VenueInstructionControllerTest'` passes
- [x] **T-6** Add the setting, off by default and on in Compose, and prove the API over HTTP and Kafka with the metric (AC-5, AC-7, AC-8)
  - files: oms-exchange-simulator application.yml, docker-compose.yml, api/VenueInstructionIntegrationTest.java, metrics/SimulatorMetricsIntegrationTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*VenueInstructionIntegrationTest' --tests '*SimulatorMetricsIntegrationTest'` passes, and `docker compose config` shows the variable as "true"
- [x] **T-7** Let a scenario pass an instruction, and let the preflight name a simulator whose API is off, test first (AC-7)
  - files: mission-control/test/stack/support/{VenueControl,ScenarioRun,scenario,preflight}.ts, test/support/FakeOms.ts, test/server/{stackScenario,stackPreflight,stackSuite}.test.ts
  - verify: `cd mission-control && npx vitest run test/server/stackScenario.test.ts test/server/stackPreflight.test.ts test/server/stackVenueControl.test.ts test/server/stackSuite.test.ts && npm run typecheck` passes
- [x] **T-8** Write the four scenarios and run them on the running stack (AC-1, AC-2, AC-3, AC-4)
  - files: mission-control/test/stack/venue.scenario.ts
  - verify: `cd mission-control && npm run verify:stack` passes with 11 scenarios
- [x] **T-9** Update the knowledge base and the two module READMEs
  - files: the pages in design.md, Knowledge Base Updates; oms-exchange-simulator/README.md, oms-contracts/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs` pass
- [x] **T-10** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0
- [x] **T-11** Show the new metric on the dashboard OMS Overview (AC-8)
  - files: oms-core/grafana/dashboards/oms-overview.json
  - verify: `cd oms-core && ./gradlew test --tests '*DashboardMetricCoverageTest'` passes

## Notes

- T-11 was added at the verify stage, after the acceptance review found that the metric is on no dashboard. It adds
  oms-core to the modules.
