# Verification — SPEC-0021: Run a read-only query service on a replica

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Test evidence is from the latest `spec verify` run (`evidence/last-run.json`,
`evidence/oms-core-1.log`, test reports in `oms-core/build/test-results/test/`). Each test was read
against its AC's *given* and *then*.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Query profile starts with Kafka unreachable; no Kafka, relay, jobs, Liquibase, leadership or advisory lock | `QueryProfileIntegrationTest#startsWithoutWriteSide`. Asserts: none of `CommandListener`, `OutboxRelay`, `OutboxDeadLetterPublisher`, `KafkaTopicsConfig`, `EndOfDayScheduler`, `ReplicaSchema`, `ReplicationHeartbeat`, `SpringLiquibase` exists; no scheduling processor or scheduled task; `databasechangelog` unchanged; leadership roles false; 0 advisory locks held by the instance's sessions after 3 s. Kafka is `localhost:1` | PASS |
| AC-2 | Command and admin endpoints 404, nothing written | `QueryProfileIntegrationTest#commandAndAdminEndpointsAre404`. Valid `OrderCreateCmd` gives 404; admin summary and dead-letters 404; counts of `orders`, `order_events`, `command_log`, `replication_heartbeat` unchanged | PASS |
| AC-3 | Every write rejected with SQLSTATE 25006 | `QueryProfileIntegrationTest#writesAreRejectedAsReadOnly`: INSERT, UPDATE, DELETE and CREATE TABLE in autocommit, and an INSERT in a `readOnly=false` transaction, each 25006; counts and table list unchanged. `QueryProfileGuardTest` (8 cases): refuses every contradicting setting, including a session setting without `READ ONLY` | PASS |
| AC-4 | Every query operation answers as on the default profile | `QueryProfileIntegrationTest#queryApiMatchesDefaultProfile`: 9 paths over the 7 operations (search, search by root, executions, execution search, events, commands, order, child order, tree) give 200 and equal JSON on both; unknown order and tree give 404 on both | PASS |
| AC-5 | `GET /orders/{id}` with `eventVersion`; unknown 404 problem | `OrderTreeQueryIntegrationTest#getOrderReturnsOrderWithEventVersion` (`eventVersion` = `txNr` 3; absent with no events), `#getOrderUnknownIs404Problem` (404, `application/problem+json`, `urn:oms:error:not-found`, detail names the id) | PASS |
| AC-6 | Tree: exactly R, C1, C2, G with parents; leaf gives itself; unknown 404 | `OrderTreeQueryIntegrationTest#treeReturnsRootAndAllDescendants` (`[R, C1, C2, G]`, parents `[null, R, R, C1]`, X excluded), `#treeOfLeafIsItself`, `#treeUnknownIs404` | PASS |
| AC-7 | `/api/orders/**` gone on either profile; both operations in the contract and api-docs | `OrderTreeQueryIntegrationTest#hiddenOrderEndpointsAreGone` (3 paths 404), `#apiDocsListNewOperations` (`getOrder`, `getOrderTree` in `/v3/api-docs`). oms-contracts build declares both and oms-core compiles against the generated `OrdersApi`. The query profile has no `/api/orders` either, since the class is deleted (note 1) | PASS |
| AC-8 | Archived order readable on the query service, 404 on the primary | `QueryServiceReplicaIntegrationTest#archivedOrderStaysReadableOnQueryService`: query instance on the world's replica. After `RetentionJob` archives the order, the primary answers 404, and the query instance returns it CLOSED with events and executions identical to before | PASS |
| AC-9 | Health shows lag; DOWN when replication stops; UP again; no component on the default profile | `QueryServiceReplicaIntegrationTest#healthReportsLagAndGoesDownWhenReplicationStops`: UP, lag ≤ 3 s, subscription active; `ALTER SUBSCRIPTION … DISABLE` gives 503, `lag-exceeded`, lag > 3000; `ENABLE` gives UP. `QueryProfileIntegrationTest#defaultProfileHasNoReplicationComponent`. `ReplicaIntegrationTest#heartbeatTableIsPublishedAndReplicated`, `#subscriptionRefreshPicksUpNewlyPublishedTable`. `ReplicationHealthIndicatorTest` (9 cases), `ReplicationHeartbeatTest` (2) | PASS |
| AC-10 | Compose: oms-query healthy on 8093, order readable within 10 s, command API 404, Mimir series | `oms-core/scripts/query-service-smoke-test.ps1`, output saved in `smoke/query-service-smoke.txt` (2026-11-29T15:54:48Z, after the last code change): 6 of 6 checks pass. The order was readable after 0.36 s, with 203 `service_name="oms-query"` series. `evidence/` is reserved for `spec verify`, so the output lives beside it (note 2) | PASS |

Notes:
1. AC-7 is asserted on the default profile. On the query profile the paths can't exist: the
   controller class is deleted, and the AC-2 test shows unknown paths are 404 there.
2. The `spec` CLI has no command to attach extra evidence, and agents may not write `evidence/`. The
   smoke output is therefore in the ticket folder, timestamped, with its exit code.

## Goal Assessment

The Goal (ticket.md) asks for six things. All are delivered:
- **A `query` runtime profile.** It disables the Kafka listener, the outbox relay, Liquibase and the
  command endpoints (AC-1, AC-2), also every scheduled job and leadership.
- **A read-only datasource** (AC-3).
- **Replication lag in health** (AC-9).
- **A PostgreSQL logical replica in docker-compose with a second oms-core instance on it.** The
  replica came from SPEC-0052, as the requester directed; `oms-query` is new (AC-10).
- **A complete query contract.** Executions by order and history by order were already contracted
  (SPEC-0020, SPEC-0035, SPEC-0070). The tree by root and the single order are added, and the hidden
  `OrderController` is gone (AC-5 to AC-7).
- **The archive, readable through the OMS again** (AC-8), as SPEC-0052's direction asked.

**What health reports.** "Replication lag" is the age of a replicated heartbeat, refined after the
independent review (finding 1). A heartbeat that is stale only because the primary's oms-core
application is down no longer reads as lag, provided the subscription is streaming and caught up.
- Proven live: oms-core stopped for 47 s, and `oms-query` stayed UP, reason `primary-idle` (appendix
  in `smoke/query-service-smoke.txt`).
- That matches what the requester means by lag: how far the replica is behind the primary's
  database.

**Left out on purpose** (proposal, Out of scope):
- routing oms-ui and the streaming service to the query service;
- the event-log `version` filter;
- replica partition maintenance;
- replica high availability.

These are listed under Follow-ups. No material gap.

## Policy Review

Against `git diff HEAD` plus untracked files (work is uncommitted on `main`).

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-contracts/src/main/openapi/oms-query-api.yml` changed. No stray contract folder (auto R01) |
| P-02 | Specification before code, generated models only | PASS | T-1 changed the contract first; `OrdersApi` regenerated; `OrderDto` reused; no hand-written model. The hand-written `/api/orders` is removed (TD-3 resolved) |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` edited; the hook enforces it |
| P-04 | Contracts evolve compatibly | PASS | Two paths added, 2.7.0 → 2.8.0, with problem+json bodies on their 404s. Nothing changed or removed in the contract. `/api/orders/**` was never in it: declared BREAKING in the approved proposal; its only consumer (`LoadSuiteRunnerTest`) moved. A grep finds no other caller in oms-ui, scripts or modules |
| P-05 | Every state change is recorded in the event log | N/A | No order state change. The query instance cannot write; the heartbeat is not order state |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing published; the query profile has Kafka off |
| P-07 | Schema changes through new Liquibase changesets | PASS | New `022-replication-heartbeat.yaml`, included last; 001–021 untouched (auto R05/R06). The publication change is context `primary` with a MARK_RAN precondition. `LiquibaseMigrationIntegrationTest#replicationHeartbeatTableIsCreatedEmpty` passes |
| P-08 | Concurrency and idempotency are explicit | PASS | No order write. The heartbeat upsert is idempotent on its key |
| P-09 | Commands and queries stay separate | PASS | The query profile has no command endpoint and a read-only session. The new operations are reads in `OrderQueryService` (`@Transactional(readOnly = true)`) |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition or pipeline change |
| P-11 | Layering and conventions | PASS | `OrderQueryController` → `OrderQueryService` → `OrderRepository`; MapStruct mapper extended with `@Named` defaults; constructor injection; existing patterns followed (`SecondInstance` → `QueryInstance`, `LeadershipHealthIndicator`, the 018 precondition) |
| P-12 | Jackson 3 only | PASS | Tests use `tools.jackson.databind`; no `com.fasterxml.jackson.databind` added (auto R03) |
| P-13 | Errors and validation follow the framework specs | PASS | 404s are Problem+JSON (`urn:oms:error:not-found`), and unknown paths go through `ResponseEntityExceptionHandler`. Nothing swallowed: heartbeat and health failures are counted or logged |
| P-14 | Test first, every AC proven by an automated test | PASS | Every AC maps to tests above, written before the code in each task; AC-10 by the scripted smoke check |
| P-15 | Observability | PASS | `service_name=oms-query` (203 series in Mimir); gauge `oms.query.replication.lag`; counter `oms.replica.heartbeat.failures`; rate-limited WARNs for heartbeat and health failures; the guard names the setting |
| P-16 | Security | PASS | Credentials from environment variables. Auto R09 warns on `${REPLICA_DB_PASSWORD:-changeme}` in compose: the same fallback pattern as the existing `postgres-replica` service, a variable, not a secret. Path ids are bound parameters. The KB recommends a read-only database role in production |
| P-17 | Simplicity and dependencies | PASS | No new library or build change. Auto R10 warns on the compose change: one container reusing the oms-core image, approved in the proposal, recorded as D8 |
| P-18 | Modules build standalone | PASS | `spec verify` ran oms-contracts, oms-core and the contract consumers (streaming service, simulator, price service); see Automated Evidence |
| P-19 | Documentation follows behaviour | PASS | Pages updated:<br>- query-api, rest-read-api, query-engine and order-query;<br>- state-store (new "Read-only query service" section) and retention-and-archive;<br>- target architecture §7.1 and §10, ADR-003 and the TD register (TD-3 resolved);<br>- local docker stack, contract-first-codegen, CLAUDE.md and `.github/copilot-instructions.md`.<br>okf-check: 0 errors; its test suite 66 of 66 |

## Independent Review

The spec-reviewer agent reviewed the implementation before the final run. Its verdict was "MET
(conditional)", with no goal gap and every AC proven by reading. Its 12 findings:

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | major | Health is heartbeat age, so stopping only the primary's oms-core makes every query instance DOWN although the replica is in sync | **Fixed** (T-14). Health also reads the subscription: `primary-idle` UP when streaming, caught up and heard from within 2 min; `no-subscription` DOWN. Unit tests for each case; proven live (oms-core stopped 47 s, query UP) |
| 2 | major | AC-10 smoke output not recorded | **Fixed** (T-18). `smoke/query-service-smoke.txt`, re-run after the last code change. `evidence/` is reserved for `spec verify` (note 2 above) |
| 3 | major | Rollout race: the primary could beat into the newly published table before `ReplicaSchema` created it on an existing replica, stalling replication of every table until restart if the replica was unreachable at start-up | **Fixed** (T-15). `ReplicationHeartbeat` writes only once `ReplicaSchema.ready()`; `ReplicationHeartbeatTest` |
| 4 | minor | Guard doesn't check `connection-init-sql`, which is what makes autocommit writes fail | **Fixed** (T-16). Must contain `READ ONLY`; `QueryProfileGuardTest#refusesASessionThatIsNotReadOnly` |
| 5 | minor | "No Liquibase" asserted only by an unchanged changelog count | **Fixed** (T-16). Also asserts no `SpringLiquibase` bean |
| 6 | minor | KB wrong on `.env` precedence: a properties-file import doesn't bind `kafka.enabled`. The real host-native risk is `DB_URL` pointing at the primary | **Fixed** (T-17). state-store and local-docker-stack corrected. A query instance on the primary now reports `no-subscription` DOWN (finding 1's fix) |
| 7 | minor | Stale `OrderEventController` / `OrderController` references | **Fixed** (T-17): contract-first-codegen.md and `.github/copilot-instructions.md` |
| 8 | minor | New 404s declare no body | **Fixed** (T-17). `application/problem+json`; the generated signatures are unchanged |
| 9 | minor | `subscriptionActive` counted any subscription in the cluster | **Fixed** (T-14). Filtered by `oms.query.subscription`, apply worker only |
| 10 | minor | Failed health query not logged | **Fixed** (T-14). WARN at most once a minute |
| 11 | minor | Refresh test could leave the world's publication changed on failure | **Fixed** (T-16). Restored in `finally` |
| 12 | minor, scope | okf-check fixes to gaps that predate this ticket (marketdata scan, `order-capture.md` link, admin paths in `covers`) | **Accepted and named here.** One line each, in files this ticket edits, so that T-10/T-12 verify really passes. Recorded in tasks.md Notes |

No unresolved finding.

## Automated Evidence

`evidence/last-run.json`: result `pass`, fingerprint `b077483922ea83ff`. It ran after the last code
change (the review fixes T-14 to T-17), with every test class above timestamped 15:57–16:07 UTC on
2026-11-29.
- **Modules:** oms-core, oms-contracts and the contract consumers oms-streaming-service,
  oms-exchange-simulator and oms-price-service; oms-knowledge-base by okf-check.
- **Policy check:** changes since main (merge-base 6334fcb5). PASS, 0 errors, 2 warnings:
  - R09 on the compose `changeme` fallback;
  - R10 on the compose change.

  Both are reviewed under P-16 and P-17 above.
- **`./gradlew check` per module, all exit 0:**

  | Module | Time | Log |
  |---|---|---|
  | oms-core | 665 s | `evidence/oms-core-1.log` |
  | oms-contracts | 2 s | `evidence/oms-contracts-1.log` |
  | oms-streaming-service | 56 s | `evidence/oms-streaming-service-1.log` |
  | oms-exchange-simulator | 111 s | `evidence/oms-exchange-simulator-1.log` |
  | oms-price-service | 13 s | `evidence/oms-price-service-1.log` |
- **oms-core test results:** 145 classes, 839 tests, 0 failures, 0 errors, 1 skipped. The skip is
  `LoadSuiteRunnerTest`, opt-in with `OMS_LOAD_SUITE=true` (see Follow-ups).
- **Earlier run:** one `spec verify` started before the independent review. It was stopped once the
  review's fixes made it stale, and is not counted.

## Follow-ups

- **Route reads to the query service:** oms-ui's REST reads and the streaming service's snapshot
  (`OMS_CORE_URL`), with their consistency rules (the proposal deferred this decision).
- **Event-log `version` filter** from target architecture §7.1.
- **Partition maintenance on the replica.** Rows after the migration sit in its default partition.
- **Read-only database role** for the query service in non-local deployments.
- **`LoadSuiteRunnerTest` (`OMS_LOAD_SUITE=true`) was not run.** Its only change is the endpoint it
  polls. That endpoint was checked by hand on the stack: `GET :8090/api/query/orders/{id}` returns
  `"state":"FILLED"`, and the old path is 404.

## Verdict

Verdict: GOAL MET
