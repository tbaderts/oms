# Tasks — SPEC-0021: Run a read-only query service on a replica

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

- [x] **T-1** Add `getOrder` and `getOrderTree` to the query contract (version 2.8.0) and regenerate (AC-5, AC-6, AC-7)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml
  - verify: `cd oms-contracts && ./gradlew build` passes and `cd oms-core && ./gradlew openApiGenerateQuery` produces `OrdersApi` with `getOrder` and `getOrderTree`
- [x] **T-2** Add changelog `022-replication-heartbeat.yaml` (table, and the publication change on the primary only) (AC-9)
  - files: oms-core/src/main/resources/db/changelog/022-replication-heartbeat.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-3** Write the failing `OrderTreeQueryIntegrationTest` (order, tree, 404s, removed `/api/orders`, api-docs), then implement `OrderQueryService.findOrder/findTree`, the mapper methods, `OrderNotFoundException` and its handler; rename `OrderEventController` to `OrderQueryController`; delete `OrderController` and `OrderReadService` (AC-5, AC-6, AC-7)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderTreeQueryIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/OrderQueryService.java, oms-core/src/main/java/org/example/oms/mapper/QueryOrderDtoMapper.java, oms-core/src/main/java/org/example/oms/service/OrderNotFoundException.java, oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java, oms-core/src/main/java/org/example/oms/api/OrderQueryController.java, oms-core/src/main/java/org/example/oms/api/OrderController.java, oms-core/src/main/java/org/example/oms/service/OrderReadService.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.OrderTreeQueryIntegrationTest' --tests 'org.example.oms.integration.OrderEventQueryIntegrationTest' --tests 'org.example.oms.integration.OrderCommandQueryIntegrationTest'` passes
- [x] **T-4** Move `LoadSuiteRunnerTest` to `/api/query/orders/{id}`, and the okf-check known item to `openapi:/orders/{orderId}/tree` (AC-7)
  - files: oms-core/src/test/java/org/example/oms/load/LoadSuiteRunnerTest.java, tools/okf-check/test/kb-coverage.test.mjs
  - verify: `cd oms-core && ./gradlew compileTestJava` passes and `grep -rn "api/orders" oms-core/src` finds only `OrderTreeQueryIntegrationTest`, which asserts the paths are gone
- [x] **T-5** Write the failing `QueryProfileGuardTest`, then implement `QueryProfileGuard` (AC-1, AC-3)
  - files: oms-core/src/test/java/org/example/oms/config/QueryProfileGuardTest.java, oms-core/src/main/java/org/example/oms/config/QueryProfileGuard.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.QueryProfileGuardTest'` passes
- [x] **T-6** Write the failing `QueryProfileIntegrationTest` (with the `QueryInstance` helper) for start-up, 404s, read-only writes and query parity; then add `application-query.yml` and `SchedulingConfig` (`@Profile("!query")`), and put `@Profile("!query")` on `CommandController`, `AdminController` and `ProjectionsEndpoint` (AC-1, AC-2, AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/QueryInstance.java, oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java, oms-core/src/main/resources/application-query.yml, oms-core/src/main/java/org/example/oms/OmsApplication.java, oms-core/src/main/java/org/example/oms/config/SchedulingConfig.java, oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/main/java/org/example/oms/api/AdminController.java, oms-core/src/main/java/org/example/oms/projection/ProjectionsEndpoint.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.QueryProfileIntegrationTest'` passes (`defaultProfileHasNoReplicationComponent` is added in T-9)
- [x] **T-7** Write the failing `ReplicaIntegrationTest#heartbeatTableIsPublishedAndReplicated`, then implement `ReplicationHeartbeat`, the subscription refresh in `ReplicaSchema`, and scheduler pool size 4 (AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/ReplicaIntegrationTest.java, oms-core/src/main/java/org/example/oms/archive/ReplicationHeartbeat.java, oms-core/src/main/java/org/example/oms/archive/ReplicaSchema.java, oms-core/src/main/resources/application.yml
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ReplicaIntegrationTest'` passes
- [x] **T-8** Write the failing `ReplicationHealthIndicatorTest`, then implement `ReplicationHealthIndicator` and the `oms.query.replication.lag` gauge (AC-9)
  - files: oms-core/src/test/java/org/example/oms/health/ReplicationHealthIndicatorTest.java, oms-core/src/main/java/org/example/oms/health/ReplicationHealthIndicator.java, oms-core/src/main/java/org/example/oms/health/ReplicationLagMetrics.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.health.ReplicationHealthIndicatorTest'` passes
- [x] **T-9** Write `QueryServiceReplicaIntegrationTest` (archived order readable, health lag up and down) and `QueryProfileIntegrationTest#defaultProfileHasNoReplicationComponent`; make them green (AC-8, AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/QueryServiceReplicaIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.QueryServiceReplicaIntegrationTest' --tests 'org.example.oms.integration.QueryProfileIntegrationTest'` passes
- [x] **T-10** Run the regression suites the change touches: archive, load, migrations and okf-check (AC-4, AC-7, AC-8)
  - files: (none)
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.RetentionJobIntegrationTest' --tests 'org.example.oms.load.LoadSuiteRunnerTest' --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes and `node --test tools/okf-check/test` passes
- [x] **T-11** Add the `oms-query` service to `docker-compose.yml` and `oms-core/scripts/query-service-smoke-test.ps1`; run the smoke check against the stack (AC-10)
  - files: docker-compose.yml, oms-core/scripts/query-service-smoke-test.ps1
  - verify: after `docker compose up -d --build oms-core oms-query`, `powershell -File oms-core/scripts/query-service-smoke-test.ps1` exits 0; its output is recorded for verification.md
- [x] **T-12** Update the knowledge-base pages listed in the design, and the CLAUDE.md monitoring line (no AC; P-19)
  - files: oms-knowledge-base/framework/query-engine.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/domain/interfaces/rest-read-api.md, oms-knowledge-base/capabilities/order-query.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/architecture/concepts/state-store.md, oms-knowledge-base/architecture/concepts/retention-and-archive.md, oms-knowledge-base/architecture/concepts/target-architecture.md, oms-knowledge-base/architecture/decisions/ADR-003-shared-table-cqrs.md, oms-knowledge-base/infrastructure/local-docker-stack.md, CLAUDE.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors
- [x] **T-14** Review fix: health reads this subscription (`no-subscription`, `primary-idle` when the heartbeat is stale but the subscription streams and is caught up, rate-limited WARN on failure); extend `ReplicationHealthIndicatorTest` first (AC-9)
  - files: oms-core/src/test/java/org/example/oms/health/ReplicationHealthIndicatorTest.java, oms-core/src/main/java/org/example/oms/health/ReplicationHealthIndicator.java, oms-core/src/main/resources/application-query.yml, oms-core/src/test/java/org/example/oms/integration/QueryServiceReplicaIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.health.ReplicationHealthIndicatorTest' --tests 'org.example.oms.integration.QueryServiceReplicaIntegrationTest'` passes
- [x] **T-15** Review fix: the heartbeat writes only once `ReplicaSchema` is ready; `ReplicationHeartbeatTest` first (AC-9)
  - files: oms-core/src/test/java/org/example/oms/archive/ReplicationHeartbeatTest.java, oms-core/src/main/java/org/example/oms/archive/ReplicationHeartbeat.java, oms-core/src/main/java/org/example/oms/archive/ReplicaSchema.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.archive.ReplicationHeartbeatTest' --tests 'org.example.oms.integration.ReplicaIntegrationTest'` passes
- [x] **T-16** Review fix: guard requires `READ ONLY` in `connection-init-sql`; AC-1 test asserts no `SpringLiquibase` bean; refresh test restores the publication in `finally` (AC-1, AC-3)
  - files: oms-core/src/test/java/org/example/oms/config/QueryProfileGuardTest.java, oms-core/src/main/java/org/example/oms/config/QueryProfileGuard.java, oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ReplicaIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.QueryProfileGuardTest' --tests 'org.example.oms.integration.QueryProfileIntegrationTest'` passes
- [x] **T-17** Review fix: problem+json body on the two new 404s; correct the KB on `.env` precedence and the new health reasons; fix stale controller references (AC-5, AC-6; P-19)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml, oms-knowledge-base/architecture/concepts/state-store.md, oms-knowledge-base/infrastructure/local-docker-stack.md, oms-knowledge-base/architecture/patterns/contract-first-codegen.md, .github/copilot-instructions.md
  - verify: `cd oms-contracts && ./gradlew build` passes and `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors
- [x] **T-18** Rebuild `oms-core` and `oms-query` in compose and re-run the smoke check, saving its output in the ticket folder (AC-10)
  - files: specs/changes/SPEC-0021-run-a-read-only-query-service-on-a-repli/smoke/query-service-smoke.txt
  - verify: `powershell -File oms-core/scripts/query-service-smoke-test.ps1` exits 0 and its output is saved to `smoke/query-service-smoke.txt`
- [x] **T-13** Run spec verify (all ACs)
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0021` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->

- **T-2 and T-3 verified together.** T-1's regenerated `OrdersApi` left oms-core uncompilable until
  T-3 implemented `getOrder` and `getOrderTree`, so T-2's migration test ran after T-3.
- **T-4 grep.** `api/orders` still appears in `OrderTreeQueryIntegrationTest`, which asserts the
  paths are gone (verify wording adjusted).
- **T-6, T-8: health group.** The `replication` health group moved from T-6 to T-8: Spring refuses a
  group whose member does not exist yet. It is named `replica`, because a group cannot share its
  component's name (design, "Changed during implementation").
- **T-10 and T-12: okf-check gaps that already existed.** On `HEAD`, `node --test
  tools/okf-check/test/*.test.mjs` already failed two tests: the admin operations paths (SPEC-0075)
  were in no page's `covers`, and `ui/order-entry.md` was linked from no capability. A third
  failure was hidden behind them: `oms-marketdata-api.yml` (SPEC-0079) was not scanned, so the
  market-data covers counted as "documented items that do not exist".
  - All three are fixed in T-12, so the task's verify is a real pass:
    - the admin paths are added to `query-api.md` `covers`;
    - `order-capture.md` links `ui/order-entry.md`;
    - `kb-coverage.test.mjs` scans `oms-marketdata-api.yml`.
  - Each fix is one line in a file this ticket already edits.
  - The verify command is `node --test tools/okf-check/test/*.test.mjs`. `node --test <dir>` doesn't
    resolve a directory on this Node version.
