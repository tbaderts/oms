# Verification — SPEC-0094: Store order notices in a structured jsonb field

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran in the `spec verify` of 2026-12-04T08:34Z with 0 failures and 0 skipped. Reports:
`oms-core/build/test-results/{test,integrationTest}`, `oms-streaming-service/build/test-results/test`,
`oms-contracts/build/test-results/test`, and the oms-ui Jest output in `evidence/oms-ui-1.log`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Poll expiry gives an `EXPIRY`/INFO notice in the DB, the query API and the published OrderMessage | `EndOfDayIntegrationTest#pollExpiryWritesNotice` checks the entity, `GET /api/query/orders/{id}` and the OrderMessage with the EXP event's `eventId`; `ApplyLifecycleActionTaskTest#expireAppendsExpiryNotice` (evidence/oms-core-1.log) | PASS |
| AC-2 | End-of-day expiry writes a notice with "DAY order expired at end of day"; an order with no expire time gets "… no expire time" | `EndOfDayIntegrationTest#endOfDayExpiryWritesNotice` (evidence/oms-core-1.log) | PASS |
| AC-3 | A venue reject gives a `VENUE_REJECT`/ERROR notice next to `rejectReason`; `text` is kept | `ExchangeWorkflowIntegrationTest#rejectWritesVenueRejectNotice`; `ApplyLifecycleActionTaskTest#rejectAppendsVenueRejectNotice`, `#blankReasonGivesDefaultText` | PASS |
| AC-4 | Two cancel rejects keep two `CANCEL_REJECT`/WARNING notices across a cancel request | `OrderLifecycleCommandProcessorTest#cancelRejectsKeepNoticeHistory`; `OrderLifecycleIntegrationTest#cancelRejectsKeepNoticeHistory` (REST and DB) | PASS |
| AC-5 | A refused replace (or cancel) on a client order gives a `REPLACE_REJECT` (`CANCEL_REJECT`) notice; a resolved cancel adds none | `PendingRequestResolverTest#refusedReplaceWritesNotice`, `#refusedCancelWritesNotice`, `#resolvedCancelWritesNoNotice`; `ClientReplaceIntegrationTest#refusedReplaceWritesNoticeOnClientOrder` | PASS |
| AC-6 | An order without notices reads as an empty list; contracts stay compatible | `OrderMessageMapperTest#noticesEmptyWhenNone`, `#noticesMapped`; `QueryOrderDtoMapperTest#noticesEmptyWhenNone`, `#noticesMapped`; `OrderMessageCompatibilityTest` (oms-contracts); `MetamodelServiceTest#noticesNotSortableOrFilterable`; `LiquibaseMigrationIntegrationTest` (10/10); every consumer's `check` exits 0 | PASS |
| AC-7 | Text truncated to 255 characters; at most 50 notices, the oldest dropped | `ApplyLifecycleActionTaskTest#longReasonTruncatedInNotice`; `OrderNoticesTest#truncatesTo255`, `#capsAtFiftyDroppingOldest`, `#appendCopies` | PASS |
| AC-8 | oms-ui shows the notices in the detail panel and a Notices column | oms-ui `ColumnConfigService.test.ts`, `DetailPanel.test.tsx` (evidence/oms-ui-1.log, 389/389); streaming `OrderMessageMapperTest#mapsNotices`, `KafkaEventStreamProviderTest#convertsQueryNotices`, `StreamedFieldsTest`, `MetadataServiceTest#listsNotices` | PASS |
| AC-9 | The OpenAPI `expireTime` and `timeInForce` descriptions are correct | `ContractDescriptionsTest#expireTimeDescriptionHasNoGtcMaxDays`, `#timeInForceSaysGoodTillCancelRefused` (oms-contracts) | PASS |

oms-streaming-service and oms-contracts tasks were up to date in the verify run (same inputs as the
07:33Z and 07:47Z runs, whose reports show the tests above passing); Gradle re-ran nothing because
nothing changed.

## Goal Assessment

The goal asked that the expiry reason not go into `text`, because `text` carries the client's or
broker's instructions. It also asked for a flexible jsonb structure for the errors and warnings the
OMS needs to keep with an order, each with a text, a severity and a type.

- `orders.notices` is a jsonb list of `{type, severity, text, time}`.
- Expiry, venue rejects, cancel rejects and replace rejects write to it. The client's `text` is never
  touched (AC-1 and AC-3 assert this).
- It travels on the query API, `OrderMessage`, the streaming service and oms-ui.
- `type` is a free string, so later writers can add kinds without a contract change.

Deliberately left out (recorded in the proposal):
- `rejectReason` stays as the latest refusal, for compatibility.
- Notices are written only by the OMS. A client cannot send one.
- No notice is backfilled for orders stored earlier.

The requester would recognise the structure they described. There is no material gap.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | `NoticeSeverity.avsc`, `OrderNotice.avsc` and the OpenAPI schemas are under oms-contracts/src/main only; policy check passed |
| P-02 | Specification before code, generated models only | PASS | Contracts changed first (T-1). `OrderNotice`/`NoticeSeverity` in `org.example.common.model` are entity-side value types, like `State`. Wire models are generated |
| P-03 | Never edit generated code | PASS | Nothing under build/generated is touched |
| P-04 | Contracts evolve compatibly | PASS | Optional Avro field with a null default; additive OpenAPI property; description-only edits. `OrderMessageCompatibilityTest` passes |
| P-05 | Every state change is recorded in the event log | PASS | Notices change only inside the REJ, CXL_REJ, REPLACE_REJ and EXP events, whose snapshots include the order |
| P-06 | Kafka only through the transactional outbox | PASS | No new producer; OrderMessage still goes through the outbox |
| P-07 | Schema changes through new Liquibase changesets | PASS | New `026-order-notices.yaml` with a rollback; no applied changeset edited |
| P-08 | Concurrency and idempotency are explicit | PASS | Written in the same transaction under the order's optimistic lock; commands are deduplicated by commandId before they apply |
| P-09 | Commands and queries stay separate | PASS | Written on the command path; the query side only maps them (`QueryOrderDtoMapper`) |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Appended in `ApplyLifecycleActionTask` and `PendingRequestResolver`, both inside existing pipelines; no new transitions |
| P-11 | Layering and conventions | PASS | Helper in `service.notice`, mappers in `mapper/`, MapStruct qualified mapping |
| P-12 | Jackson 3 only | PASS | No `com.fasterxml.jackson.databind` import added |
| P-13 | Errors and validation follow the framework specs | N/A | No new validation or error response |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC maps to passing tests (table above) |
| P-15 | Observability | PASS | The `ApplyLifecycleActionTask` INFO log line includes `notice=` |
| P-16 | Security | PASS | `OrderMapper` ignores `notices` on create, so a client cannot inject one; oms-ui renders the text as text |
| P-17 | Simplicity and dependencies | PASS | One column, one record, one helper; no new dependency |
| P-18 | Modules build standalone | PASS | Each impacted module's `check` passes standalone in the verify run |
| P-19 | Documentation follows behaviour | PASS | KB: order.md, domain-model.md, order-lifecycle.md, order-expiry-and-close.md, FR-012, admin-ui.md; okf-check 0 errors |

## Independent Review

The spec-reviewer agent's verdict was MET. It found every AC proven, every policy PASS and no
material goal gap. Its four findings were all minor:

1. **AC-1's `time` was asserted only on the persisted order**, not in the query response or the
   published message. **Fixed:** `EndOfDayIntegrationTest#pollExpiryWritesNotice` now checks
   `$.notices[0].time` is not empty and the published notice's `time` is not null.
2. **AC-2's "no expire time" case was expired by the poll, not by end of day.** **Fixed:** that
   order is now expired by `endOfDayService.run(...)`. It still gets "DAY order expired: no expire
   time", because the reason checks for a missing expire time first.
3. **oms-ui `FieldMetadata.type` did not include `'notices'`**, which `MetamodelService` now
   reports. **Fixed:** added to the union in `types/types.ts`. `tsc` shows only the two existing
   tsconfig deprecation warnings.
4. **verification.md was unfilled.** **Resolved:** this document.

After the fixes, `EndOfDayIntegrationTest` passed 13/13 on its own, and `spec verify` was re-run
for fresh evidence (below): PASS.

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-04T08:34:18Z (after the review fixes), result `pass`, policy check PASS (no errors or
warnings, scope: changes since main, merge-base 13682436).

| Module | Command | Exit | Seconds |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | 2 |
| oms-core | `./gradlew check` (unit + integration) | 0 | 905 |
| oms-streaming-service | `./gradlew check` | 0 | 4 |
| oms-exchange-simulator | `./gradlew check` | 0 | 3 |
| oms-price-service | `./gradlew check` | 0 | 4 |
| oms-ui | `npm test` (47 suites, 389 tests) | 0 | 28 |
| oms-ui | `gradlew check` | 0 | 44 |

## Follow-ups

- The streaming service's `KafkaEventStreamProvider#convertQueryDtoToOrderDto` doesn't map
  `rejectReason`. This predates this ticket.
- OpenWiki pages on the order model will need regenerating.

## Verdict

Verdict: GOAL MET
