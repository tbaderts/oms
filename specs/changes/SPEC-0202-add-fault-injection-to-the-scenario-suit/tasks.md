# Tasks — SPEC-0202: Add fault injection to the scenario suite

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

- [x] **T-1** Try the broker outage by hand on the running stack, before any code (AC-6)
  - files: none; the result goes to Notes
  - verify: with the stack up, `docker compose stop broker`, a create over REST, 15 s, `docker compose start broker`: the create answers 201, the order ends FILLED, and no other container was restarted
- [x] **T-2** Add `fault` and `correctedQty` to the control API contract and generate its models, test first (AC-10)
  - files: oms-contracts/src/main/openapi/oms-simulator-api.yml, VenueInstructionContractTest.java
  - verify: `cd oms-contracts && ./gradlew test --tests '*VenueInstructionContractTest'` passes
- [x] **T-3** Repeat the venue's answers, or lose its accept or fill, test first (AC-1, AC-2)
  - files: oms-exchange-simulator engine/{ExchangeEngine,SimOrder}.java, engine/ExchangeEngineFaultTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*ExchangeEngine*'` passes
- [x] **T-4** Send the fill before the accept, or a fill larger than the order, test first (AC-3, AC-4)
  - files: engine/ExchangeEngine.java, engine/ExchangeEngineFaultTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*ExchangeEngine*'` passes
- [x] **T-5** Bust or correct the fill, test first, also as Avro commands on Kafka (AC-5)
  - files: engine/{CommandSink,ExchangeEngine}.java, kafka/CommandGateway.java, RecordingSink.java, ExchangeEngineFaultTest.java, VenueInstructionIntegrationTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*ExchangeEngine*' --tests '*CommandGateway*' --tests '*VenueInstructionIntegrationTest'` passes
- [x] **T-6** Refuse instructions whose fields contradict each other, test first (AC-10)
  - files: api/VenueInstructionController.java, api/VenueInstructionControllerTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*VenueInstructionControllerTest'` passes
- [x] **T-7** Count the faults, log them, and show them on the dashboard, test first (AC-1)
  - files: metrics/SimulatorMetrics.java, SimulatorMetricsIntegrationTest.java, oms-core/grafana/dashboards/oms-overview.json
  - verify: `cd oms-exchange-simulator && ./gradlew check` and `cd oms-core && ./gradlew test --tests '*DashboardMetricCoverageTest'` pass
- [x] **T-8** Read the dead letters in the suite, fail on an unexpected one, and redrive one, test first (AC-1, AC-3, AC-4, AC-7)
  - files: mission-control src/server/kafka/EventConsumer.ts and its callers, src/server/oms/OmsClient.ts, test/stack/support/{OrderRecords,ScenarioRun,scenario,stackConfig,VenueControl}.ts, test/server/{KafkaEventSource,OmsClient,stackRecords,stackScenario}.test.ts
  - verify: `cd mission-control && npx vitest run test/server/KafkaEventSource.test.ts test/server/OmsClient.test.ts test/server/stackRecords.test.ts test/server/stackScenario.test.ts && npm run typecheck` passes
- [x] **T-9** Cause and end the faults of the stack: guard process, row lock, release of a hold, port check, test first with a stand-in for docker (AC-9)
  - files: test/stack/support/{StackFaults,brokerGuard,compose,verifyStack,StackVerification}.ts, test/server/{stackFaults,stackVerification}.test.ts
  - verify: `cd mission-control && npx vitest run test/server/stackFaults.test.ts test/server/stackVerification.test.ts && npm run typecheck` passes
- [x] **T-10** Prove that a load run survives a lost broker connection, and fix the reader if it does not (AC-8)
  - files: test/server/RunEngine.test.ts, test/support/FakeBroker.ts; src/server/{run/RunEngine,kafka/EventConsumer}.ts only if needed
  - verify: `cd mission-control && npx vitest run test/server/RunEngine.test.ts test/server/KafkaEventSource.test.ts` passes
- [x] **T-11** Write the eight scenarios and run them on the running stack (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8)
  - files: mission-control/test/stack/{venueFaults,lock,broker}.scenario.ts
  - verify: `cd mission-control && npm run verify:stack` passes with 19 scenarios
- [x] **T-12** Interrupt the real suite once during the outage and once during the lock (AC-9)
  - files: none; the result goes to Notes
  - verify: after SIGINT the broker runs, `pg_stat_activity` shows no session of the suite, and no marker file is left
- [x] **T-13** Update the knowledge base and the module READMEs
  - files: the pages in design.md, Knowledge Base Updates; mission-control/README.md, oms-exchange-simulator/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs` pass
- [x] **T-14** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- Nothing starts before SPEC-0201 is committed: it is verified in the same checkout, changes `docker-compose.yml` and uses the same stack.
- If T-1 shows that a service does not recover by itself, the ticket is blocked with that finding (design D2).
- 2027-01-01: waiting for SPEC-0201, whose verification runs in this checkout. The code, tests and pages of T-2 to T-11 and T-13 are drafted outside the repository. The
  Vitest files of the draft pass; its Java code has not been compiled and no scenario has run. No task is done before its check has passed here.
- The guard process is `brokerGuard.mjs`, not `.ts`, so that plain `node` runs it.
- The Kafka test of the bust and the correction, and the check of the counter, are in `VenueInstructionIntegrationTest`, which already has the control API turned on.
- T-1, 2027-01-02, by hand on the running stack: broker stopped 08:50:18, create answered 201 in 0.2 s, the order stayed UNACK for 15 s, broker started 08:50:35, order FILLED 38 s later.
  oms-core, the simulator, the schema registry, the price service and Keycloak kept their start times. The stack was started after SPEC-0201 and SPEC-0204 were committed.
- When the whole stack starts at once, the schema registry can give up after 40 s because the broker is slow. That is its start-up check, not a failed recovery.
- T-11, 2027-01-02: 19 of 19 scenarios, twice, built in a worktree at HEAD plus this change, because oms-core of the checkout was being changed for SPEC-0205. For the second run
  `vitest.stack.config.ts` sets `NODE_ENV`: with Vitest's own value kafkajs uses test settings for its retries, so the outage would not have met the settings of Mission Control.
- T-12, 2027-01-02, `npm run test:stack` interrupted as a process group: SIGINT during the lock and SIGKILL during the lock: 0.2 s later no session of the suite in `pg_stat_activity`.
  SIGINT during the outage: 1.0 s later the broker ran, and neither the marker file nor the guard was left.
- First full `spec verify`, 2027-01-02: every command passed but oms-core's `check`. No test failed; the test JVM crashed after 26 minutes (SIGSEGV in compiled code of Liquibase's
  `InsertGenerator.generateValues`, OpenJDK 25.0.5.1+2). This ticket changes no Java code of oms-core, and the same code passed in the run of SPEC-0205 and in CI. The run was repeated.
