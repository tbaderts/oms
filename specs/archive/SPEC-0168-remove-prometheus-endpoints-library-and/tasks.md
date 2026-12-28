# Tasks — SPEC-0168: Remove Prometheus endpoints, library and test image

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

- [x] **T-1** Read counters and gauges of the load suite from `/actuator/metrics` (AC-6)
  - files: oms-core/src/test/java/org/example/oms/load/ActuatorMetrics.java, ActuatorMetricsTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.ActuatorMetricsTest'` passes
- [x] **T-2** Read the SLA histograms of the load suite from Mimir, and fail early when it is unreachable (AC-6, AC-7)
  - files: oms-core/src/test/java/org/example/oms/load/{MimirHistograms,HistogramSnapshot,MimirHistogramsTest,HistogramSnapshotTest}.java, PrometheusSnapshot*.java (deleted)
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.MimirHistogramsTest' --tests 'org.example.oms.load.HistogramSnapshotTest'` passes
- [x] **T-3** Switch the load suite runner to the two sources (AC-6, AC-7)
  - files: oms-core/src/test/java/org/example/oms/load/LoadSuiteRunnerTest.java, DevTokenClient.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.*'` passes and no `actuator/prometheus` is left in the package
- [x] **T-4** Evaluate the alert rule cases on Mimir instead of promtool (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/{RuleCaseEvaluator,RuleCaseEvaluatorTest,AlertRuleEvaluationTest}.java, oms-core/src/test/resources/alerting/rule-tests.yml
  - verify: `cd oms-core && ./gradlew test --tests '*RuleCaseEvaluatorTest' integrationTest --tests '*AlertRuleEvaluationTest'` passes
- [x] **T-5** Move the remaining oms-core tests off the endpoint and assert it is gone (AC-1, AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/{OperatorAccess,OutboxHold,PreTradeLimit,OtlpExport}IntegrationTest.java, oms-core/build.gradle, oms-core/src/main/resources/application*.yml, SecurityConfig.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*OperatorAccessIntegrationTest' --tests '*OutboxHoldIntegrationTest' --tests '*PreTradeLimitIntegrationTest' --tests '*OtlpExportIntegrationTest'` passes
- [x] **T-6** Remove the library and endpoint from the exchange simulator (AC-1)
  - files: oms-exchange-simulator/build.gradle, src/main/resources/application.yml, SimulatorMetricsIntegrationTest.java, PriceServiceKafkaIntegrationTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests '*SimulatorMetricsIntegrationTest' --tests '*PriceServiceKafkaIntegrationTest'` passes
- [x] **T-7** Remove the library and endpoint from the price service (AC-1)
  - files: oms-price-service/build.gradle, src/main/resources/application.yml, PriceServiceApiTest.java
  - verify: `cd oms-price-service && ./gradlew test --tests '*PriceServiceApiTest'` passes
- [x] **T-8** Remove the endpoint from the exposure lists of the streaming service and oms-ui (AC-1)
  - files: oms-streaming-service and oms-ui: src/main/resources/application.yml, ActuatorEndpointsTest.java
  - verify: `./gradlew test --tests '*ActuatorEndpointsTest'` passes in both modules
- [x] **T-9** Fail `check` of the five services when a Prometheus artifact is on the runtime classpath (AC-2)
  - files: build.gradle of the five services
  - verify: `./gradlew verifyNoPrometheus` passes in the five services, and failed in oms-core with the dependency still present
- [x] **T-10** Read the authentication failures in the smoke test from `/actuator/metrics` (AC-3)
  - files: oms-core/scripts/auth-smoke-test.ps1, OmsAuth.psm1
  - verify: `grep -rn actuator/prometheus oms-core/scripts` finds nothing
- [x] **T-11** Update CLAUDE.md, the READMEs, comments and the knowledge base (AC-1)
  - files: CLAUDE.md, oms-core/README.md, docker-compose.yml, oms-core/mimir-config.yml, oms-knowledge-base/
  - verify: the `oms-knowledge-base` commands of `specs/config.json` pass
- [x] **T-12** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- Readers move first (T-1 to T-4), the endpoint goes after them.
- `cockpit.yaml` changed before this plan; its key was renamed by DC-0020.
