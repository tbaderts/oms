# Verification — SPEC-0105: Enforce account entitlements on queries and streams

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Fixture accounts are unique per run (`A1-<run>`, `A2-<run>`), so rows other tests leave in the
shared database cannot match. Readers carry real JWTs through the real filter chain.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | R1's search shows O1 only, total 1 | `QueryEntitlementIntegrationTest#restrictedReaderSearchSeesOnlyEntitledOrders` (evidence/oms-core-1.log); resolver cases `AccountEntitlementResolverTest` | PASS |
| AC-2 | `account=A2` filter intersected: empty page, total 0 | `QueryEntitlementIntegrationTest#accountFilterIsIntersectedWithEntitlement` (evidence/oms-core-1.log) | PASS |
| AC-3 | O2 on `/orders/{id}`, `/tree`, `/events`, `/commands`: 404 like an unknown id; O1 200 | `QueryEntitlementIntegrationTest#unentitledOrderReadsAnswerLikeUnknownOrder` (keys, type, title, content type compared), `#allAccountsReaderKeepsEmptyArrayForUnknownOrder` (design D4) (evidence/oms-core-1.log) | PASS |
| AC-4 | R1's `/executions` and `/executions/search`: O1's fill only, total 1 | `QueryEntitlementIntegrationTest#restrictedReaderSeesOnlyEntitledExecutions` (evidence/oms-core-1.log) | PASS |
| AC-5 | RA sees both; R0 sees empty pages and 404 | `QueryEntitlementIntegrationTest#allAccountsAndNoEntitlementReaders` (evidence/oms-core-1.log); live stack: client tokens carry `["*"]`, trader-1 the 54 seeded accounts, ops-1 `["*"]` (tasks.md Notes, T-23) | PASS |
| AC-6 | Same results on the `query` profile | `QueryProfileIntegrationTest#entitlementsApplyOnQueryInstance` (now compares body keys, type, title and content type like AC-3) (evidence/oms-core-1.log); live `query-service-smoke-test.ps1` 10/10 | PASS |
| AC-7 | R1's streams: snapshot and live A1 only, nothing for A2 | `EntitledStreamIntegrationTest#subscriberReceivesOnlyEntitledSnapshotAndLiveEvents` (real RSocket server and Kafka; RA receiving the A2 events proves they were consumed), `KafkaEventStreamProviderTest#liveEventsFilteredByEntitlement`, `OmsQueryClientTest#snapshotRequestsCarryTheSubscribersToken`, `AccountEntitlementTest` (evidence/oms-streaming-service-*.log); oms-ui `RSocketStreamingService.test.ts` "sends bearer auth metadata with each stream request" (evidence/oms-ui-*.log); live: SPEC-0110 e2e journey (trader-1, ACC-SMOKE) passed, `auth-smoke-test.ps1` 6/6 | PASS |
| AC-8 | No, foreign-key or expired token: stream errors, nothing delivered | `RSocketAuthenticationIntegrationTest#streamsRejectMissingInvalidOrExpiredToken` (both routes; valid token gets the stream; `health` open) (evidence/oms-streaming-service-*.log); live: `auth-smoke-test.ps1` "orders.stream without a token refused" | PASS |
| AC-9 | `oms_executions` record carries `account`; old schema still reads it | `ExecutionMessageMapperTest#accountComesFromTheOrder`, `PointerOutboxIntegrationTest#executionRecordsCarryTheOrdersAccount` (evidence/oms-core-1.log); `ExecutionCompatibilityTest#accountIsOptional`, `#newSchemaReadsBaselineAndBack` (evidence/oms-contracts-1.log) | PASS |
| AC-10 | `/api/test/orders/stream` is 404 | `TestStreamControllerTest#ordersSseEndpointIsGone` (full `@SpringBootTest`, dev profile) (evidence/oms-streaming-service-*.log) | PASS |

## Goal Assessment

The goal is that a reader sees only the orders and executions of the accounts they are entitled
to, closing review finding S-4. Every reader-facing surface is covered:

- **Query API:** `/search`, `/orders/{id}` with its tree, events and commands, `/executions` and
  `/executions/search`, on oms-core and on the `query` replica profile. Filtering is in SQL, and it
  denies by default.
- **Streams:** both RSocket streams authenticate every request. The snapshot is read with the
  subscriber's own token, and live events are filtered by account.
- **SSE:** the unfiltered dev SSE endpoint is gone.

Every caller of the stack kept working, as checked on the rebuilt stack: oms-ui and its e2e journey,
the smoke scripts, the load suite and mission-control (both `oms-dev-tools`, so `*`), and the
`.http` templates.

Exclusions are deliberate and named in the proposal:
- `/api/query/admin/**` stays ops-only under SPEC-0098.
- There are no command-side entitlements.
- An entitlement change does not apply to a stream that is already open; it takes effect at the
  next subscription.

No material gap.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Avro field and OpenAPI changes only in `oms-contracts/src/main/{avro,openapi}` |
| P-02 | Specification before code, generated models only | PASS | `Execution.avsc` and `oms-query-api.yml` changed first; code uses the generated `Execution` and DTOs |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` edited |
| P-04 | Contracts evolve compatibly | PASS | `account` is `["null","string"]`, default null, appended last (`ExecutionCompatibilityTest`). The OpenAPI change adds 404 responses and descriptions, version 3.2.0 → 3.3.0. The RSocket bearer requirement is a breaking change for stream clients, declared BREAKING in the proposal; oms-ui, the smoke script and the docs were updated with it |
| P-05 | Every state change is recorded in the event log | N/A | Reads only; no state change added |
| P-06 | Kafka only through the transactional outbox | PASS | `account` is set in the outbox payload mappers (`ExecutionMessageMapper`, `OutboxPayloads` pointer resolution); publishing still goes only through `OutboxRelay` |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change (design index decision; watch item TD-16) |
| P-08 | Concurrency and idempotency are explicit | PASS | No new writes. Pointer resolution memoises one snapshot per `(orderId, version)` per batch, and the result is deterministic for a given row |
| P-09 | Commands and queries stay separate | PASS | Enforcement only in query controllers and services; command path untouched |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No state transitions |
| P-11 | Layering and conventions | PASS | Controllers resolve the entitlement once and pass it to services. Filters are JPA `Specification`s in `org.example.oms.security`. ArchUnit rules pass in `oms-core check`, and their allow lists were not widened |
| P-12 | Jackson 3 only | PASS | Only new `com.fasterxml` import is the annotation `@JsonIgnore` (allowed) in the streaming `ExecutionDto` |
| P-13 | Errors and validation follow the framework specs | PASS | Unentitled reads raise the existing `OrderNotFoundException` and get the same `urn:oms:error:not-found` problem body as an unknown id |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC maps to a passing automated test (table above) |
| P-15 | Observability | PASS | Resolver and stream handlers log the principal and the size of the entitlement (DEBUG/INFO), never the account list or the token (`Subscriber#toString` hides it) |
| P-16 | Security | PASS | Deny by default (no claim reads nothing). The decision is taken from the validated token, never from request parameters. Existence is not disclosed (404 like unknown). The streaming service validates issuer, signature, audience and expiry, and forwards no token of its own. A Keycloak client and its secret were removed, and no new secret was added |
| P-17 | Simplicity and dependencies | PASS | New dependencies only in oms-streaming-service (OAuth2 resource server, `spring-security-rsocket`, `spring-security-test`), justified in design D-list; policy-check WARNs on `build.gradle` and `docker-compose.yml` are covered by the design's decisions and "Changed during implementation". 0097's hand-written token provider and filter were deleted |
| P-18 | Modules build standalone | PASS | Each module's own `check`/`test` ran in `spec verify` |
| P-19 | Documentation follows behaviour | PASS | KB: `framework/query-engine.md`, `domain/interfaces/query-api.md`, `capabilities/real-time-streaming.md`, `domain/model/execution.md`, `domain/interfaces/message-api.md`, `infrastructure/local-docker-stack.md`, ADR-007 amendment, technical-debt register (TD-16, S-4 closed); module docs `oms-streaming-service/README.md`, `docs/FILTERED_STREAMING.md`, `ANALYSIS.md`; `okf-check` 0 errors |

## Independent Review

The spec-reviewer agent's verdict was MET, with five minor findings:

1. **Streaming README still showed unauthenticated RSocket use.** Fixed: added an authentication
   note, the `OMS_AUTH_*` and accounts-claim settings in the configuration table, and a client
   example that sends bearer metadata the way oms-ui does.
2. **Evidence was not final and `verification.md` was not filled in while the reviewer ran.**
   Resolved: this document, and the fresh `spec verify` run below (which includes oms-ui
   `npm test`).
3. **AC-6 compared only the problem `type`.** Fixed: `QueryProfileIntegrationTest#entitlementsApplyOnQueryInstance`
   now compares body keys, `type`, `title` and content type, as AC-3 does.
4. **AC-9's backward compatibility is shown by an Avro reader/writer compatibility check rather than
   decoding a record.** Accepted as is: it is the right direction (old reader, new writer) and the
   repository's established pattern. An optional round-trip is listed under Follow-ups.
5. **EXECUTION pointer rows now also need the order snapshot** (observation, not a defect).
   Accepted: the ORDER pointer of the same aggregate and version already depends on that snapshot,
   so no new stuck state arises.

## Automated Evidence

`node specs/tools/spec.mjs verify SPEC-0105`, `evidence/last-run.json`: ran at
2026-12-06T11:34:26Z, result `pass`, fingerprint `db790c0165b5bedb`. This run came after the
reviewer fixes, which were the last change.

- Policy check (changes since main, merge-base 0ec21ca5): PASS. Two P-17 WARNs, for
  `docker-compose.yml` and `oms-streaming-service/build.gradle`; both decisions are recorded in
  design.md.
- oms-contracts `check`: exit 0 (`oms-contracts-1.log`).
- oms-core `check`, unit and integration: exit 0 after 856 s (`oms-core-1.log`). In this run,
  `QueryEntitlementIntegrationTest` ran 6 tests, `QueryProfileIntegrationTest` 8,
  `PointerOutboxIntegrationTest` 7, `ExecutionMessageMapperTest` 4 and
  `AccountEntitlementResolverTest` 15. None failed or was skipped.
- oms-streaming-service `check`: exit 0 (`oms-streaming-service-1.log`). `EntitledStreamIntegrationTest`,
  `RSocketAuthenticationIntegrationTest` and `TestStreamControllerTest` all passed.
- oms-exchange-simulator `check` (`oms-exchange-simulator-1.log`) and oms-price-service `check`
  (`oms-price-service-1.log`): exit 0.
- oms-ui `npm test`: exit 0, 52 files, 415 tests passed (`oms-ui-1.log`). oms-ui Gradle `check`:
  exit 0 (`oms-ui-2.log`).

Live stack (T-23, tasks.md Notes), on images rebuilt from fresh boot jars with Keycloak re-imported:
- `query-service-smoke-test.ps1`: 10 of 10 checks passed.
- `lgtm-smoke-test.ps1`: exit 0.
- `auth-smoke-test.ps1`: 6 of 6 checks passed.
- SPEC-0110 e2e `order-fill.spec.ts`: passed.
- `okf-check`: 0 errors.

## Follow-ups

- Optional: an Avro round-trip test encoding `Execution` with the new schema and decoding with the
  baseline (reviewer finding 4).
- TD-16 watch item: an `(account, id)` index on `orders` if restricted searches page slowly.
- The developer cockpit's stream views (if any are added) must send bearer metadata.

## Verdict

Verdict: GOAL MET
