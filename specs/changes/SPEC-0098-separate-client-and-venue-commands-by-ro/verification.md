# Verification — SPEC-0098: Separate client and venue commands by role

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Integration tests run in `oms-core` `check` (log `evidence/oms-core-*.log`, reports in
`oms-core/build/test-results/{test,integrationTest}`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `oms-client` token gets 403 `urn:oms:error:forbidden` for the 11 venue/ops commands; nothing changes | `CommandAuthorizationIntegrationTest#clientTokenIsForbiddenEveryVenueAndOpsCommand` (11 cases, real filter chain; asserts 403, type, detail, and unchanged state, txNr and `order_events`/`command_log`/`executions`/`outbox` rows); `CommandControllerWebMvcTest#forbiddenCommandIs403ProblemAndNeverDispatched` (never dispatched) | PASS |
| AC-2 | `oms-client` creates, cancel-requests and replace-requests as before (201, 200, 200) | `CommandAuthorizationIntegrationTest#clientTokenCreatesCancelsAndReplaces` | PASS |
| AC-3 | `oms-venue` accepts (200) and fills (201) to FILLED; its create is 403 and creates nothing | `CommandAuthorizationIntegrationTest#venueTokenAcceptsAndFillsButCannotCreate` | PASS |
| AC-4 | Each of 15 types × 4 roles dispatched only per the table; no OMS role → 403; mapping removed → 403 | `CommandAuthorizerTest#eachRoleIsAllowedExactlyItsTable` (60 cases over the real `CommandRegistrations`), `#theFifteenCommandsCoverEveryRegisteredType`, `#tokenWithoutOmsRoleIsForbiddenEverything`, `#unionOfRoles`, `#typeWithEmptyRoleSetIsForbiddenForEveryRole`, `#unregisteredTypeIsForbidden`; `CommandRegistryCompletenessTest#everyEntryDeclaresItsApprovedRoles`; `TokenRolesConverterTest` (4); through the chain, a role-less token in `CommandAuthorizationIntegrationTest#refusalWritesNoCommandLogRow` | PASS |
| AC-5 | Admin outbox summary and dead letters: ops 200, client and venue 403 forbidden problem | `OperatorAccessIntegrationTest#adminOperationsNeedOps`, `#refusedRequestWritesOneWarnLine`. SPEC-0099's redrive operations are not in the tree yet, so that clause does not apply | PASS |
| AC-6 | Health and info open as today on both instances; prometheus, metrics, rebuild: 401 / 403 client / success ops | `OperatorAccessIntegrationTest#healthAndInfoStayOpen`, `#metricsPrometheusAndRebuildNeedOps` (also guards the `/actuator` base path the matchers assume), `#queryServiceActuatorRules` (profile `query` instance on the same DB). On the rebuilt compose stack: `/actuator/prometheus` on 8090 and 8093 and the admin summary answer 401 without a token, 403 for `oms-dev-tools` and `oms-venue-dev`, 200 for `oms-ops-dev` | PASS |
| AC-7 | Kafka accept/fill and the expiry job applied with no role check, same source and principal | `CommandAuthorizationIntegrationTest#kafkaAndSchedulerCommandsAreNotRoleChecked` (KAFKA / `sim-1`, SCHEDULER / `oms-core:expiry`); the whole existing Kafka suite passes unchanged | PASS |
| AC-8 | Exactly one WARN line with principal, type and order id; no `command_log` row | `CommandAuthorizationIntegrationTest#refusalWritesNoCommandLogRow` (real HTTP path: exactly one WARN on the request thread, with principal, type and order id; `command_log` unchanged); `CommandAuthorizerTest#refusalWritesExactlyOneWarnLine` (MDC, null order id for a create, control characters neutralised) | PASS |

Beyond the tests, against the rebuilt stack (`docker compose up -d --build oms-core oms-query`,
Keycloak realm re-imported): `lgtm-smoke-test.ps1`, `query-service-smoke-test.ps1` and
`auth-smoke-test.ps1` exit 0, and `oms-ui` `npm run e2e` passes (MARKET BUY → FILLED as `trader-1`).

## Goal Assessment

Goal: "Separate client commands from venue commands by role, and restrict the actuator and admin
endpoints, so a client cannot accept, reject, fill, bust or correct its own orders."

Over the command API this is met: a client-only token cannot send any venue or operations command
(AC-1), each command type is bound to roles declared on its registry entry and refused by default
(AC-4), and the admin operations and operator actuator endpoints need `oms-ops` on both instances
(AC-5, AC-6). Existing callers keep working with the right role (the e2e journey, the smoke scripts,
the load suite with an ops token, the `.http` templates, the simulator over Kafka).

Gap, stated plainly: **S-3 is closed for REST only.** The Kafka commands topic stays unauthenticated,
so anyone with broker access can still send venue commands. The approved proposal put that path out
of scope; it is recorded as TD-15 in the technical-debt register. S-1 (actuator exposure) is closed.

Behaviour changes for callers: an unregistered command type over REST is now 403 (was 501); the
admin view in oms-ui needs a user with `oms-ops` (`ops-1`), `trader-1` gets 403 there.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-contracts/src/main/openapi/{oms-cmd-api,oms-query-api}.yml` changed |
| P-02 | Specification before code, generated models only | PASS | 403 responses and role notes documented before the code; no hand-written models |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` edited |
| P-04 | Contracts evolve compatibly | PASS | Documentation-only additions (cmd 3.9.0, query 3.2.0); `CommandBaseContractTest#versionIs390`, `#forbiddenResponsesAreDocumented`. The behaviour break for callers without a role is the ticket's intent |
| P-05 | Every state change is recorded in the event log | PASS | A refusal changes no state; nothing to record (AC-1 asserts no rows) |
| P-06 | Kafka only through the transactional outbox | PASS | No Kafka code touched |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | The check is stateless and runs before dispatch; no new shared state |
| P-09 | Commands and queries stay separate | PASS | Command check in the command controller; admin queries guarded by path in the filter chain |
| P-10 | State transitions go through the state machine and task pipeline | PASS | The dispatcher and pipelines are untouched; the refusal happens before dispatch |
| P-11 | Layering and conventions | PASS | `org.example.oms.security` package; ArchUnit and `CommandRoutingStructureTest` pass without widened lists |
| P-12 | Jackson 3 only | PASS | No Jackson 2 import |
| P-13 | Errors and validation follow the framework specs | PASS | RFC 7807 problem `urn:oms:error:forbidden` from `GlobalExceptionHandler`, also for filter-chain refusals via `ForbiddenAccessHandler`; documented in `framework/exception-handling.md` |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | See the AC table; tests written before the code per task |
| P-15 | Observability | PASS | One WARN audit line per refusal with principal, type, order id (MDC) and roles held; order id sanitised against log forging |
| P-16 | Security | PASS | Deny by default; roles from the verified token only. R09 warns on `docker-compose.yml` dev secrets `${OMS_VENUE_DEV_SECRET:-dev-venue-secret}` / `${OMS_OPS_DEV_SECRET:-dev-ops-secret}`: environment variables with dev defaults, the pattern SPEC-0097 uses for the local Keycloak; not production credentials |
| P-17 | Simplicity and dependencies | PASS | No new dependency. R10 flags only the compose env additions for the dev Keycloak, recorded in design.md |
| P-18 | Modules build standalone | PASS | `spec verify` builds each affected module and its consumers standalone |
| P-19 | Documentation follows behaviour | PASS | KB (command-api, query-api, admin-ui, actors, exception-handling, local-docker-stack, observability, TD-15), oms-core README, `rest.http`, `lifecycle.http` updated; okf-check 0 errors |

## Independent Review

The spec-reviewer agent judged the ACs met on condition that `OperatorAccessIntegrationTest` passes
in the verify run (it does). Findings:

1. **[major] Developer cockpit oms-core tiles now get 401** (`cockpit.yaml` `metricsUrl` and the
   `kind: scrape` panels read `/actuator/prometheus` without a token). Accepted as a follow-up, not
   fixed here: the developer cockpit has no way to send a token, and pointing the tiles at Mimir
   would drop their stated purpose (working on a host-native bootRun without the stack) and some
   metric names differ in Mimir. The design recorded it as a follow-up; it is listed below. The
   cockpit's health checks (`/actuator/health`) are unaffected.
2. **[minor] Path matchers instead of `EndpointRequest`.** Fixed with a guard:
   `OperatorAccessIntegrationTest#metricsPrometheusAndRebuildNeedOps` now fails if the actuator base
   path or management port is changed, so the matchers cannot silently stop applying.
3. **[minor] Log forging through the order id in the audit line.** Fixed: `CommandAuthorizer`
   replaces control characters in the logged order id (and MDC); asserted in
   `CommandAuthorizerTest#refusalWritesExactlyOneWarnLine`.
4. **[minor] "Exactly one WARN line" only asserted at unit level.** Fixed: the integration test now
   captures the root logger on the request thread and asserts exactly one WARN line with principal,
   type and order id.
5. **[minor] verification.md unfilled, T-18 open.** Resolved by this document and the verify run.

Goal gap noted by the reviewer (S-3 open on the Kafka path) is stated in the Goal Assessment; it is
out of scope by the approved proposal and recorded as TD-15.

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-06T08:34:09Z, result **pass**, fingerprint `641fe8ef01b6054a`,
modules oms-core, oms-contracts, oms-streaming-service, oms-exchange-simulator, oms-price-service.

| Module | Command | Exit |
|---|---|---|
| oms-core | `./gradlew check` | 0 (the full run took 1098 s in the previous round on the same fingerprint; up to date here) |
| oms-contracts | `./gradlew check` | 0 |
| oms-streaming-service | `./gradlew check` | 0 |
| oms-exchange-simulator | `./gradlew check` | 0 |
| oms-price-service | `./gradlew check` | 0 |

Policy check: PASS, no errors; warnings R09 (P-16, dev secret defaults in `docker-compose.yml`) and
R10 (P-17, compose env change), both reviewed above. oms-core reports: 1009 unit and 474 integration
tests, 0 failures; `CommandAuthorizationIntegrationTest` 15/15 and `OperatorAccessIntegrationTest`
5/5. The previous round failed only on oms-streaming-service's
`OtlpExportIntegrationTest#orderUpdateIsReceivedInTheProducersTraceAndExported` (OTLP trace timeout
under load, a module this ticket does not touch); it passed alone and in this full re-run.

## Follow-ups

- Developer cockpit: send an `oms-ops` token for oms-core's `/actuator/prometheus` scrape tiles (or
  move them to Mimir), and give its API Explorer per-role tokens (venue and ops commands).
- Kafka commands topic authentication (TD-15), to close S-3 on the Kafka path.
- A metric for refused attempts, for alerting (SPEC-0100 may pick up the WARN line).

## Verdict

Verdict: GOAL MET
