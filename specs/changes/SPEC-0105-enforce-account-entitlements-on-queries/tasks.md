# Tasks — SPEC-0105: Enforce account entitlements on queries and streams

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

### Contracts (oms-contracts)

- [x] **T-1** Write `ExecutionCompatibilityTest#accountIsOptional` (failing), then append the optional `account` field (`["null","string"]`, default null, doc as in the design) after `execRefId` in `Execution.avsc`; leave `compat/Execution-baseline.json` unchanged; clean-build so the embedded schema is regenerated (AC-9)
  - files: oms-contracts/src/main/avro/Execution.avsc, oms-contracts/src/test/java/org/example/common/contracts/ExecutionCompatibilityTest.java
  - verify: `cd oms-contracts && ./gradlew clean build` passes, including `ExecutionCompatibilityTest#accountIsOptional` and the existing `#newSchemaReadsBaselineAndBack`
- [x] **T-2** Document entitlements in `oms-query-api.yml`: the "Entitlements (SPEC-0105)" paragraph in `info.description`; entitled-rows sentences on `/search`, `/executions`, `/executions/search`; the new 404 wording on `/orders/{orderId}` and `/tree` (plus "nodes of accounts the reader is not entitled to are omitted"); the new `404` problem response on `/events` and `/commands`, replacing "whether the order exists is answered by searchOrders". No parameter, schema or operationId change (AC-3)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml
  - verify: `cd oms-contracts && ./gradlew build` passes, and `cd oms-core && ./gradlew openApiGenerateQuery compileJava` passes with no generated method signature change (no controller edit needed)

### oms-core: entitlement resolution

- [x] **T-3** Give SPEC-0097's default test principal (shared test-token helper / `jwt()` default, assumption A2) the claim `oms_accounts: ["*"]`, add a helper that mints restricted tokens (a claim list, or no claim) for this ticket's tests, and let `QueryInstance` token minting take a claims override (no AC; baseline guard before enforcement)
  - files: the SPEC-0097 test-token helper under oms-core/src/test/java/org/example/oms/, oms-core/src/test/java/org/example/oms/integration/QueryInstance.java
  - verify: `cd oms-core && ./gradlew check` passes (behaviour unchanged; the baseline before enforcement)
- [x] **T-4** Write `AccountEntitlementResolverTest#claimCases` (failing; case table: list claim, single-string claim, `*` anywhere gives ALL, missing claim / empty list / non-JWT authentication gives NONE, blanks trimmed, configurable claim name); then add `AccountEntitlement` (record, `ALL`, `NONE`, `permits`) and `AccountEntitlementResolver` (`current()`, DEBUG log per request) in `org.example.oms.security` (or 0097's security package, A5), and `oms.security.entitlements.accounts-claim: oms_accounts` in application.yml (AC-1, AC-5)
  - files: oms-core/src/main/java/org/example/oms/security/AccountEntitlement.java, oms-core/src/main/java/org/example/oms/security/AccountEntitlementResolver.java, oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/example/oms/security/AccountEntitlementResolverTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.security.AccountEntitlementResolverTest'` passes

### oms-core: enforcement on query reads

- [x] **T-5** Create `QueryEntitlementIntegrationTest` (extends `AbstractFillFlowIntegrationTest`; fixture O1/`A1` and O2/`A2`, each LIVE with one fill via the command path; tokens R1 `["A1"]`, RA `["*"]`, R0 no claim) with `restrictedReaderSearchSeesOnlyEntitledOrders` and `accountFilterIsIntersectedWithEntitlement` (failing); then add `AccountEntitlementSpecifications.orders(e)` (ALL → conjunction, empty → disjunction, else `account IN`), make `OrderQueryService.search` take the entitlement and AND it onto `OrderSpecifications.dynamic(params)`, and have `QueryController#searchOrders` pass `resolver.current()` (AC-1, AC-2)
  - files: oms-core/src/main/java/org/example/oms/security/AccountEntitlementSpecifications.java, oms-core/src/main/java/org/example/oms/service/OrderQueryService.java, oms-core/src/main/java/org/example/oms/api/QueryController.java, oms-core/src/test/java/org/example/oms/integration/QueryEntitlementIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.QueryEntitlementIntegrationTest'` passes for `restrictedReaderSearchSeesOnlyEntitledOrders` and `accountFilterIsIntersectedWithEntitlement`
- [x] **T-6** Add `unentitledOrderReadsAnswerLikeUnknownOrder` and `allAccountsReaderKeepsEmptyArrayForUnknownOrder` (failing); then `OrderQueryService.findOrder(orderId, e)` / `findTree(rootOrderId, e)` filter by `e.permits(account)` (unpermitted root → empty → 404; unpermitted descendants omitted), and `OrderQueryController` gets `requireVisible(orderId, e)` on `/events` and `/commands` (ALL → no check, today's `200 []`; otherwise `findOrder` must be present, else `OrderNotFoundException`) (AC-3)
  - files: oms-core/src/main/java/org/example/oms/service/OrderQueryService.java, oms-core/src/main/java/org/example/oms/api/OrderQueryController.java, oms-core/src/test/java/org/example/oms/integration/QueryEntitlementIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.QueryEntitlementIntegrationTest'` passes, including both new methods (the 404 bodies for O2 and for a random id share keys, `type` and `title`)
- [x] **T-7** Add `restrictedReaderSeesOnlyEntitledExecutions` (failing); then add `AccountEntitlementSpecifications.executions(e)` (`orderId IN (select o.orderId from Order o where o.account in :accounts)`) and `projection(e)`, thread the entitlement through `ExecutionQueryService.search` and `OrderExecutionProjectionQueryService.find` (an explicit `account` parameter is intersected), and pass `resolver.current()` from `ExecutionViewController` (AC-4)
  - files: oms-core/src/main/java/org/example/oms/security/AccountEntitlementSpecifications.java, oms-core/src/main/java/org/example/oms/service/ExecutionQueryService.java, oms-core/src/main/java/org/example/oms/service/OrderExecutionProjectionQueryService.java, oms-core/src/main/java/org/example/oms/api/ExecutionViewController.java, oms-core/src/test/java/org/example/oms/integration/QueryEntitlementIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.QueryEntitlementIntegrationTest'` passes, including `restrictedReaderSeesOnlyEntitledExecutions`
- [x] **T-8** Add `allAccountsAndNoEntitlementReaders` (RA sees O1, O2 and both fills; R0 gets empty pages with `totalElements` 0 and 404 on `/orders/{O1}`); fix anything it exposes (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/QueryEntitlementIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.QueryEntitlementIntegrationTest'` passes, all six methods green
- [x] **T-9** Add `QueryProfileIntegrationTest#entitlementsApplyOnQueryInstance` (R1 token against `QueryInstance` over HTTP: `/search` returns [O1] with `totalElements` 1, `/orders/{O2}` → 404); fix any wiring the `query` profile lacks (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.QueryProfileIntegrationTest'` passes

### oms-core: `account` on the execution message

- [x] **T-10** Write `ExecutionMessageMapperTest#accountComesFromTheOrder` (failing); then set `account` from the order in `toExecutionMessage(execution, order, version)` (null-safe) and add the `account` parameter to `toExecutionMessageUnderRoot(execution, rootOrderId, account, version)`, updating its callers to compile (AC-9)
  - files: oms-core/src/main/java/org/example/oms/mapper/ExecutionMessageMapper.java, oms-core/src/main/java/org/example/oms/service/OutboxPayloads.java, oms-core/src/test/java/org/example/oms/mapper/ExecutionMessageMapperTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.mapper.ExecutionMessageMapperTest'` passes
- [x] **T-11** Write `PointerOutboxIntegrationTest#executionRecordsCarryTheOrdersAccount` (failing); then in `OutboxPayloads#recordOf` take the EXECUTION pointer's account from `snapshotOf(row)` at `(orderId, aggregateVersion)`, memoised per `(orderId, version)` within one `resolve(rows)` batch so the ORDER pointer of the same fill shares the read (AC-9)
  - files: oms-core/src/main/java/org/example/oms/service/OutboxPayloads.java, oms-core/src/test/java/org/example/oms/integration/PointerOutboxIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PointerOutboxIntegrationTest'` passes (pointer and payload records both carry `account` = `A1`)
- [x] **T-12** Run the whole oms-core suite with enforcement on and fix regressions; existing query tests must pass through the `*` default principal, not by weakening assertions (AC-1, AC-3, AC-9)
  - files: none expected; any test-only fix is recorded under Notes
  - verify: `cd oms-core && ./gradlew check` passes

### oms-streaming-service

- [x] **T-13** Add the OAuth2 resource-server starter, `spring-security-rsocket` and test `spring-security-test` (Boot-managed versions; remove 0097's OAuth2 client dependency if nothing else uses it); write `AccountEntitlementTest#claimCases` with the same case table as oms-core (failing), then add `org.example.streaming.security.AccountEntitlement` with `static from(Jwt, String claim)` (AC-7)
  - files: oms-streaming-service/build.gradle, oms-streaming-service/src/main/java/org/example/streaming/security/AccountEntitlement.java, oms-streaming-service/src/test/java/org/example/streaming/security/AccountEntitlementTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.security.AccountEntitlementTest'` passes
- [x] **T-14** Write `RSocketAuthenticationIntegrationTest#streamsRejectMissingInvalidOrExpiredToken` (`streaming.kafka.enabled=false`, test `ReactiveJwtDecoder` on a local RSA key; no token / foreign-key token / expired token on both routes → error and no element; `health` without a token → "OK") (failing); then add `RSocketSecurityConfig` (`@EnableRSocketSecurity`, `rsocket.jwt(...)`, setup and `health` permitted, other requests authenticated), the permit-all, CSRF-off `SecurityWebFilterChain` keeping HTTP 8092 as today, the reactive `AuthenticationPrincipalArgumentResolver` in `RSocketConfig#messageHandler`, and in application.yml `spring.security.oauth2.resourceserver.jwt.issuer-uri: ${OIDC_ISSUER_URI}`, the audience check on `${OIDC_AUDIENCE}` and `streaming.security.entitlements.accounts-claim: oms_accounts`; remove 0097's client-credentials registration (AC-8)
  - files: oms-streaming-service/src/main/java/org/example/streaming/security/RSocketSecurityConfig.java, oms-streaming-service/src/main/java/org/example/streaming/config/RSocketConfig.java, oms-streaming-service/src/main/resources/application.yml, oms-streaming-service/src/main/resources/application-test.yml, oms-streaming-service/src/test/java/org/example/streaming/security/RSocketAuthenticationIntegrationTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.security.RSocketAuthenticationIntegrationTest'` passes
- [x] **T-15** Rewrite `TestStreamControllerTest` around `ordersSseEndpointIsGone` (`@WebFluxTest(TestStreamController.class)`, profile `dev`, permit-all chain imported: `GET /api/test/orders/stream` → 404, `GET /api/test/health` → 200), replacing `sseOrderStreamHasNoSnapshotEndMarker` (failing); then delete `TestStreamController#streamOrdersSSE` (AC-10)
  - files: oms-streaming-service/src/main/java/org/example/streaming/controller/TestStreamController.java, oms-streaming-service/src/test/java/org/example/streaming/controller/TestStreamControllerTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.controller.TestStreamControllerTest'` passes
- [x] **T-16** Write `OmsQueryClientTest#snapshotRequestsCarryTheSubscribersToken` (failing); then give `fetchOrderSnapshot` and `fetchExecutionSnapshot` a `bearerToken` parameter sent as `Authorization: Bearer …` on every page request, remove 0097's client-credentials exchange filter, and remove the unused `fetchAllOrders`, `fetchOrdersWithFilter` and `fetchOrders` (AC-7)
  - files: oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java, oms-streaming-service/src/test/java/org/example/streaming/client/OmsQueryClientTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.client.OmsQueryClientTest'` passes
- [x] **T-17** Add `ExecutionMessageMapperTest#mapsAccountForFilteringButNotOnTheWire` (failing); then add `ExecutionDto.account` with `@JsonIgnore` (`com.fasterxml.jackson.annotation`) and map `fill.getAccount()` in the streaming `ExecutionMessageMapper` (AC-7)
  - files: oms-streaming-service/src/main/java/org/example/streaming/model/ExecutionDto.java, oms-streaming-service/src/main/java/org/example/streaming/mapper/ExecutionMessageMapper.java, oms-streaming-service/src/test/java/org/example/streaming/mapper/ExecutionMessageMapperTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.mapper.ExecutionMessageMapperTest'` passes
- [x] **T-18** Write `KafkaEventStreamProviderTest#liveEventsFilteredByEntitlement` (restricted subscriber gets A1 only, ALL gets both, a null-account fill goes to ALL only, SNAPSHOT_END never dropped) (failing); then introduce `Subscriber(AccountEntitlement entitlement, String bearerToken)`, make both `EventStreamProvider` methods take it, remove the unfiltered `getOrderEventStream(boolean)` / `getExecutionEventStream(boolean)` overloads, pass the token to `OmsQueryClient`, and AND the entitlement onto the live-branch predicate only (AC-7)
  - files: oms-streaming-service/src/main/java/org/example/streaming/service/Subscriber.java, oms-streaming-service/src/main/java/org/example/streaming/service/EventStreamProvider.java, oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java, oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` passes
- [x] **T-19** Write `EntitledStreamIntegrationTest#subscriberReceivesOnlyEntitledSnapshotAndLiveEvents` (Kafka Testcontainer as in `StreamErrorPolicyIntegrationTest`, `@MockitoBean OmsQueryClient` answering per token and verified to receive it, test `ReactiveJwtDecoder`, real `RSocketRequester` on the random port; R1 and RA on both routes; A1/A2 orders and fills produced; asserts after RA received the A2 events) (failing); then make `TradeBlotterController#streamOrders` / `streamExecutions` take `@AuthenticationPrincipal Jwt`, build the `Subscriber` from the claim and the token value, and log `principal` and the entitlement size on subscription; update `TradeBlotterControllerRoutesTest` for the new signatures (AC-7)
  - files: oms-streaming-service/src/main/java/org/example/streaming/controller/TradeBlotterController.java, oms-streaming-service/src/test/java/org/example/streaming/controller/TradeBlotterControllerRoutesTest.java, oms-streaming-service/src/test/java/org/example/streaming/kafka/EntitledStreamIntegrationTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.kafka.EntitledStreamIntegrationTest' --tests 'org.example.streaming.controller.TradeBlotterControllerRoutesTest'` passes
- [x] **T-20** Run the whole streaming suite and fix regressions (AC-7, AC-8, AC-10)
  - files: none expected; any fix is recorded under Notes
  - verify: `cd oms-streaming-service && ./gradlew check` passes

### oms-ui

- [x] **T-21** Add the case "sends bearer auth metadata with each stream request" to `RSocketStreamingService.test.ts` (failing); then give `RSocketStreamingService` a token-provider constructor argument (default: SPEC-0097's `getAccessToken()`), await it before each `requestStream`, and build composite metadata with the routing entry and `encodeBearerAuthMetadata(token)` under `MESSAGE_RSOCKET_AUTHENTICATION` (rsocket-core 0.0.29); a retry fetches a fresh token (AC-7)
  - files: oms-ui/frontend/src/services/RSocketStreamingService.ts, oms-ui/frontend/src/services/RSocketStreamingService.test.ts
  - verify: `cd oms-ui/frontend && npm test -- RSocketStreamingService` passes (both RSocketStreamingService test files, on the runner SPEC-0110 set up), and the full `npm test` passes

### Wiring: compose and the dev identity provider

- [x] **T-22** In SPEC-0097's committed realm export: add the client scope `oms-entitlements` with a multivalued user-attribute mapper `oms_accounts` (access token) as a default scope of every client; give `trader-1` every account in SPEC-0102's seed (at least `load-account`, `ACC-PERF`, `ACC-SMOKE`, `ACC-EXP`, `ACC-1`, `A1`); give the ops user and every client-credentials or test client (smoke scripts, load suite, mission-control, any venue client) `oms_accounts = ["*"]`; remove the oms-streaming-service client-credentials client. In root `docker-compose.yml` give `oms-streaming-service` `OIDC_ISSUER_URI` / `OIDC_AUDIENCE` and drop its client-credentials env (AC-5, AC-7)
  - files: the SPEC-0097 realm export (path as 0097 committed it), docker-compose.yml
  - verify: `docker compose config -q` exits 0; the realm export parses as JSON (`node -e "JSON.parse(require('fs').readFileSync(process.argv[1]))" <realm file>`); a grep shows `oms_accounts` on trader-1 listing every account in the 0102 seed changelog, `*` on the ops user and on each non-UI client, and no streaming-service client
- [x] **T-23** On the rebuilt compose stack, check the end-to-end paths that depend on the claims: `docker compose up -d --build`, then `powershell -File oms-core/scripts/query-service-smoke-test.ps1` and `powershell -File oms-core/scripts/lgtm-smoke-test.ps1`, and SPEC-0110's e2e journey (MARKET BUY on `ACC-SMOKE` / XSIM → FILLED, visible in the streaming blotters) (AC-5, AC-7)
  - files: none
  - verify: both scripts exit 0 and the e2e journey passes; results recorded under Notes. Needs Docker; if the stack cannot be started, stop and ask the requester to run it

### Knowledge base

- [x] **T-24** Document query entitlements: an "Entitlements" section in `framework/query-engine.md` (claim, `*`, deny by default, SQL filtering, the executions subquery, intersection with `account`, D4's 404 rule) and the matching rules in `domain/interfaces/query-api.md` (AC-1, AC-3)
  - files: oms-knowledge-base/framework/query-engine.md, oms-knowledge-base/domain/interfaces/query-api.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 and both pages mention `oms_accounts`
- [x] **T-25** Document streams and the message field: `capabilities/real-time-streaming.md` (BREAKING bearer metadata per request, snapshot with the subscriber's token, live filtering by account, null-account fills only to all-accounts subscribers, no mid-stream entitlement change, dev SSE removed); `account` on the `oms_executions` record in `domain/model/execution.md` and `domain/interfaces/message-api.md`; drop the SSE endpoint from `oms-streaming-service/ANALYSIS.md` (AC-7, AC-9, AC-10)
  - files: oms-knowledge-base/capabilities/real-time-streaming.md, oms-knowledge-base/domain/model/execution.md, oms-knowledge-base/domain/interfaces/message-api.md, oms-streaming-service/ANALYSIS.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and `grep -rn "api/test/orders/stream" oms-knowledge-base oms-streaming-service/ANALYSIS.md` finds only mentions of its removal
- [x] **T-26** Add the entitlements section to SPEC-0097's security/authentication page (or to `infrastructure/local-docker-stack.md`'s identity-provider section if 0097 made no such page): the claim, `*`, who holds what in the dev realm, and the streaming service validating tokens without a client-credentials token. In `architecture/technical-debt/technical-debt-register.md` add the watch item "no `orders.account` index; add `(account, id)` if restricted searches get slow" and mark S-4 closed (AC-5, AC-8)
  - files: the SPEC-0097 security page or oms-knowledge-base/infrastructure/local-docker-stack.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and the register has the `orders.account` watch item and S-4 marked closed

### Verification

- [x] **T-27** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0105` exits 0

## Notes

- Order: this ticket is implemented after SPEC-0097, 0098 and 0099 (batch order … 0097 → 0098 → 0099 → 0105 → 0100). Names that come from 0097/0098 (the test-token helper, `QueryInstance` token minting, the `org.example.oms.security` package, `OIDC_ISSUER_URI` / `OIDC_AUDIENCE`, the realm export path, `getAccessToken()`) are the design's assumptions A1–A5; use whatever those tickets actually committed.
- T-3 must land before any enforcement task: under deny-by-default every existing query test depends on the `*` default principal.
- Plan-brief decisions applied: entitlements come from the `oms_accounts` claim, `*` = every account; ops, service and test clients get `*`; no index on `orders.account` (technical-debt watch item, T-26). The account set is `load-account`, `ACC-PERF`, `ACC-SMOKE`, `ACC-EXP`, `ACC-1`, `A1` plus whatever SPEC-0102's grep added; the e2e journey uses `ACC-SMOKE` on XSIM (no ACC-E2E).
- The simulator needs no token (it reaches oms-core over Kafka). The load suite's client carries `*` (T-22); the load suite itself is not rerun here (SPEC-0101 runs last).
- Deploy order for the Avro change: oms-contracts → oms-core → oms-streaming-service.
- T-23 needs a running Docker stack; it is the only task that may need the requester.
- Progress (implement): T-1, T-2, T-4..T-11, T-13..T-22 and T-24..T-26 verified and ticked. T-3 and T-12 share one verify (`cd oms-core && ./gradlew check`), which passed (BUILD SUCCESSFUL, 14 min, 2026-12-06); the first T-3 run had one failure, a Testcontainers container-launch error in `OrderEventQueryIntegrationTest`; the re-run exposed that this class, `OrderTreeQueryIntegrationTest` and `QuerySearchVersionIntegrationTest` run without a caller as standalone `@SpringBootTest`s, fixed by `@WithEveryOmsRole` (assertions unchanged, see design.md Changed during implementation). T-23 runs on the rebuilt stack after the full check.
- T-23 results (2026-12-06, rebuilt oms-core/oms-query/streaming-service/oms-ui images from fresh boot jars, Keycloak re-created so the realm re-imported): tokens from oms-dev-tools, oms-venue-dev and oms-ops-dev carry `oms_accounts: ["*"]`; Keycloak token evaluation for oms-ui gives trader-1 the 54 seeded accounts (incl. ACC-SMOKE, ACC-PERF, load-account) and ops-1 `["*"]`. `query-service-smoke-test.ps1` 10 checks, 0 failed; `lgtm-smoke-test.ps1` exit 0 (50 panels, 0 failed); `auth-smoke-test.ps1` (updated: subscribes with `--authBearer`, and checks a tokenless subscription is refused) 6 checks, 0 failed; SPEC-0110 e2e `order-fill.spec.ts` (trader-1, ACC-SMOKE) 1 passed. Note: the oms-core and streaming Dockerfiles copy the host boot jar, so `./gradlew bootJar` must run before `docker compose up --build`.
