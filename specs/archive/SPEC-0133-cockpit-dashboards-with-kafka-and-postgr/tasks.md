# Tasks — SPEC-0133: Cockpit dashboards with Kafka and Postgres coverage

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

- [x] **T-1** Add Alloy's Kafka and Postgres exporters, relabel to `service_name`, scrape and remote-write to Mimir; pass the DB credentials to the `alloy` service in compose; confirm every exporter metric name in design §1 exists, amending the design table on any difference (AC-3, AC-4, AC-5)
  - files: oms-core/alloy-config.alloy, docker-compose.yml, specs/changes/SPEC-0133-cockpit-dashboards-with-kafka-and-postgr/design.md
  - verify: after `docker compose up -d alloy` and 1 min, Mimir `/prometheus/api/v1/query` returns series for `pg_up` with service_name postgres and postgres-replica, `kafka_brokers{service_name="kafka"}`, consumer-group lag (`kafka_consumergroup_lag` since T-9, see design Decisions), and the slot, connection, xact, deadlock, size and blks metrics of the design table (or their corrected names)
- [x] **T-2** Write `SourceMetersTest` against fixture sources, then implement `SourceMeters` (builder, registry shorthand, `@Timed`, `@Observed`, same-file `static final String` constants) (AC-6)
  - files: oms-core/src/test/java/org/example/oms/testsupport/SourceMeters.java, oms-core/src/test/java/org/example/oms/testsupport/SourceMetersTest.java, oms-core/src/test/resources/fixtures/meters/
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.testsupport.SourceMetersTest'` passes
- [x] **T-3** Write `DashboardMetricCoverageTest` (`everyRegisteredMetricIsOnADashboard`, `anUncoveredMetricIsNamed` with a fixture dashboard) and the `EXCLUDED` map with a reason per entry; run it red (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/DashboardMetricCoverageTest.java, oms-core/src/test/resources/fixtures/dashboards/
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.DashboardMetricCoverageTest'` passes `anUncoveredMetricIsNamed` and fails `everyRegisteredMetricIsOnADashboard` naming exactly the uncovered metrics listed in design Context
- [x] **T-4** Extend `GrafanaDashboardsTest`: `oms-infrastructure.json` in `EXPECTED`, `targets()` descends into `row.panels`, known set = `KnownMeters` ∪ `SourceMeters` ∪ pinned `ExporterMetrics`, metric pattern `oms_|simulator_|kafka_dead_letters`; add `cockpitRowHasOneHealthTilePerComponent`; share `ExporterMetrics` with `AlertRulesProvisioningTest`'s known set (AC-1, AC-6, AC-8)
  - files: oms-core/src/test/java/org/example/oms/integration/GrafanaDashboardsTest.java, oms-core/src/test/java/org/example/oms/testsupport/ExporterMetrics.java, oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest'` runs and fails only `cockpitRowHasOneHealthTilePerComponent` and `dashboardsAreProvisionedFromTheRepository` (no cockpit row, no oms-infrastructure.json yet)
- [x] **T-5** Add the Cockpit row to "OMS Overview": eight health tiles with 0/1 → DOWN/UP mappings and the six headline tiles with links, existing panels shifted down (AC-1, AC-2)
  - files: oms-core/grafana/dashboards/oms-overview.json
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest.cockpitRowHasOneHealthTilePerComponent'` passes
- [x] **T-6** Create the "OMS Infrastructure" dashboard (uid `oms-infrastructure`) with the Kafka, Postgres and Replication rows of design §3 (AC-3, AC-4, AC-5)
  - files: oms-core/grafana/dashboards/oms-infrastructure.json
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest'` passes
- [x] **T-7** Cover the remaining OMS metrics: Services row on "OMS Overview" (simulator, price, streaming overflow, auth failures), retention failures/partitions dropped and event-log sampled on existing panels, limit checks p95 and outbox drains on "OMS Pipeline" (AC-6)
  - files: oms-core/grafana/dashboards/oms-overview.json, oms-core/grafana/dashboards/oms-pipeline.json
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.DashboardMetricCoverageTest'` passes and `./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest'` still passes
- [x] **T-8** Write promtool cases for `oms-kafka-consumer-lag` and `oms-database-down` and add both uids to `RULE_UIDS` (red), then add the two rules with annotations, runbook URLs and panel links to "OMS Infrastructure" (AC-8)
  - files: oms-core/src/test/resources/alerting/rule-tests.yml, oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java, oms-core/grafana/provisioning/alerting/oms-rules.yml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest' --tests 'org.example.oms.integration.AlertRulesProvisioningTest' --tests 'org.example.oms.integration.AlertingProvisioningContainerTest'` passes
- [x] **T-9** Make `dashboard-panel-check.ps1` descend into `row.panels` and add the new rare-event panels to `$MayBeEmpty`; restart grafana and run it after traffic (AC-4, AC-7)
  - files: oms-core/scripts/dashboard-panel-check.ps1
  - verify: `docker compose up -d grafana` then `powershell -File oms-core/scripts/lgtm-smoke-test.ps1` exits 0 and its panel check lists the oms-infrastructure panels with no FAIL and no unexpected EMPTY
- [x] **T-10** Write `infrastructure-monitoring-check.ps1` (S133-AC-1..AC-8 steps of design §6, restarts in `finally`) and run it on the compose stack (AC-1, AC-2, AC-3, AC-4, AC-5, AC-8)
  - files: oms-core/scripts/infrastructure-monitoring-check.ps1
  - verify: `powershell -File oms-core/scripts/infrastructure-monitoring-check.ps1` exits 0 with every S133 line PASS, and `docker compose ps` shows exchange-simulator and postgres-replica running afterwards
- [x] **T-11** Update the knowledge base: observability.md (Alloy exporters, Kafka/Postgres metrics, Cockpit, Services row, OMS Infrastructure, two alerts with runbooks, the new check script, resources), local-docker-stack.md (Alloy credentials and targets), log.md (AC-9)
  - files: oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/infrastructure/local-docker-stack.md, oms-knowledge-base/log.md
  - verify: `cd oms-knowledge-base && node ../tools/okf-check/okf-check.mjs . && node ../tools/okf-check/check-kb-refs.mjs .. && node ../tools/docs-check/docs-check.mjs --root ..` exit 0
- [x] **T-12** Run oms-core's full check
  - files: (none)
  - verify: `cd oms-core && ./gradlew check` passes
- [x] **T-13** Run spec verify
  - files: specs/changes/SPEC-0133-cockpit-dashboards-with-kafka-and-postgr/verification.md
  - verify: `node specs/tools/spec.mjs verify SPEC-0133` exits 0
- [x] **T-14** Declare `grafana/` and the other services' main sources as inputs of oms-core's `test` and `integrationTest` tasks, so the coverage and dashboard checks re-run when a dashboard or a meter changes (review finding 1) (AC-6)
  - files: oms-core/build.gradle
  - verify: after a green `./gradlew test`, editing a dashboard JSON or a sibling module's Java source makes the next `./gradlew test` execute (not UP-TO-DATE); reverting restores UP-TO-DATE

## Notes

- T-14 (2026-12-16): added after the independent review (finding 1): the coverage test could stay
  up to date after a dashboard or meter change because `test` did not declare those files as inputs.

- T-9 (2026-12-16): the LGTM smoke test found Alloy crash-looping (36 restarts) after a Docker restart,
  because the built-in Kafka exporter fails Alloy's startup without a broker. Kafka moved to a
  `kafka-exporter` container and the lag metric to `kafka_consumergroup_lag` (design Decisions); the
  dashboards, rules, tests, scripts and knowledge base were changed with it, and T-8 is re-run.

- T-4: `everyOmsMetricInTheDashboardsExists` also failed red, on the same missing `oms-infrastructure.json`
  (it reads every file in `EXPECTED`); T-6 turns it green with the other two.

- T-3 (2026-12-16): the source scan found four meters the design's gap list missed
  (`oms_admin_redrive`, `oms_projection_rebuild`, `oms_order_place_processor_process`,
  `oms_execution_lifecycle_processor_process`); design Context and §4 now include them, and T-7 covers them.

- T-1 comes first because every panel and rule query depends on the exporter metric names; a
  difference is fixed in design.md before T-5.
- T-3 and T-4 are written red on purpose; T-5..T-8 turn them green.
- T-9 and T-10 need the full compose stack (`docker compose up -d`); T-10 stops and restarts
  exchange-simulator and postgres-replica, so it should run in a quiet window (no load run or other
  session's verify in progress).
