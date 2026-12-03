# Verification — SPEC-0089: Derive expire time for every order from TIF

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran in the second `spec verify` run of 2026-12-03, after the review fixes (oms-core
reports `oms-core/build/test-results/test/TEST-*.xml`: 1026 tests, 0 failures, 0 errors; the one
skip is the existing `LoadSuiteRunnerTest`;
`evidence/oms-core-1.log`, `evidence/oms-ui-1.log`, `evidence/oms-contracts-1.log`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A DAY or no-TIF order created at 10:00 New York time expires at 17:00 that day, in the DB, the query API and `OrderMessage`; one created at 17:30 expires at 17:00 the next day | `OrderExpireTimeIntegrationTest#dayOrderCarriesTodaysCutoffInDbQueryAndMessage` checks the `orders` row, `GET /api/query/orders/{id}` `expireTime` and the consumed `OrderMessage.expireTime`, plus the 17:30 and no-TIF cases. `ExpireTimePolicyTest#dayOrderBeforeCutoff…`, `#dayOrderAfterCutoff…`, `#dayOrderAtCutoff…`, `#noTimeInForceIsDay`, `#cutoffFollowsZoneAcrossDst`, and `AssignExpireTimeTaskTest#dayOrderGetsTheCutoffAfterItsReceivedTime`, `#withoutReceivedTimeTheClockIsUsed` | PASS |
| AC-2 | IOC, FOK, at-the-opening, at-the-close and good-till-crossing orders expire at the same day's cutoff | `ExpireTimePolicyTest#sessionBoundTimesInForceExpireAtNextCutoff` (parameterised over all five) and `OrderExpireTimeIntegrationTest#sessionBoundOrderExpiresAtTheCutoff` (AT_THE_CLOSE, persisted) | PASS |
| AC-3 | A GTC order created on day D expires at the cutoff of day D + 365 | `ExpireTimePolicyTest#gtcExpiresAfterMaxDaysAtCutoff`, `#gtcMaxDaysMustBePositive`; `AssignExpireTimeTaskTest#gtcOrderGetsItsMaximumLifetime`; `OrderExpireTimeIntegrationTest#gtcOrderCarriesMaxLifetime` (persisted) | PASS |
| AC-4 | GTD keeps the client's `expireTime`; a non-GTD order's client value is replaced | `OrderExpireTimeIntegrationTest#gtdKeepsClientExpireTimeAndDayIgnoresIt` (persisted); `AssignExpireTimeTaskTest#gtdKeepsClientExpireTime`, `#nonGtdReplacesClientExpireTime`; `ExpireTimePolicyTest#gtdKeepsClientExpireTimeOthersIgnoreIt` | PASS |
| AC-5 | GTD without `expireTime`, or with one at or before now: REST returns 400 naming `expireTime` and persists no order or event; Kafka persists no order | `OrderExpireTimeIntegrationTest#gtdWithoutOrPastExpireTimeIsRejectedOverRest` checks both cases: status 400, the body names `expireTime`, 0 `orders` rows for the clOrdId, and the total `order_events` count is the same before and after the request. `CommandListenerKafkaIntegrationTest#gtdCreateWithoutExpireTimeIsNotPersisted`: consumed, outcome logged and not APPLIED, 0 orders. `ValidateOrderTaskTest#gtdWithoutExpireTimeFails`, `#gtdWithPastExpireTimeFails` (now and now − 1 s) | PASS |
| AC-6 | A DAY market order under a GTC client gets the DAY value; without its own TIF it carries the client's `expireTime` | `BuildMarketOrderTaskTest#marketOrderWithOwnTimeInForceGetsItsOwnExpireTime` (GTC client, DAY market order → 17:00 NY the same day), `#marketOrderWithoutTimeInForceInheritsClientExpireTime`, `#gtdMarketOrderTakesClientExpireTime`; `OrderPlaceIntegrationTest#marketOrderExpireTimeFollowsItsTimeInForce` (persisted, end to end: a market order without a TIF inherits its client order's `expireTime`, and a DAY market order placed under a GTC client gets `nextCutoff(receivedTime)`, earlier than the client's 365-day expiry) | PASS |
| AC-7 | LIVE and UNACK orders of any TIF go to EXP with an event and a message once `expireTime` passes; not-yet-due and finished orders are unchanged; a second run adds no EXP event | `EndOfDayIntegrationTest#expiryPollExpiresEveryTimeInForceOnceDue`: GTD (LIVE and UNACK), GTC, AT_THE_CLOSE and DAY orders become EXP with an EXP last event, and the GTC expiry is published as EXP on `orders`; GTD and GTC orders not yet due stay LIVE; a FILLED order stays FILLED; the second `expireDue` leaves the event count unchanged. Also `#endOfDayClosesOrdersThePollExpiredAfterCutoff` (design D5), `#endOfDayExpiresDayOrders`, `#stepsAreIdempotent`, `EndOfDayServiceTest`, `EndOfDaySchedulerTest#runsTheStepsAtTheClocksInstant` | PASS |
| AC-8 | After the backfill, no LIVE or UNACK order has a null `expireTime`, and each value follows AC-1 to AC-3 from the received time | `ExpireTimeBackfillIntegrationTest#backfillsNullExpireTimeByRule` (DAY, no TIF received after the cutoff, GTC, and legacy GTD get exact values; 0 LIVE/UNACK rows with null) and `#backfillIsIdempotent` (a second run writes 0 and leaves `tx_nr` unchanged) | PASS |
| AC-9 | The query API has no `tifTimestamp`, the table has no `tif_timestamp` column, Liquibase validates, and `OrderMessage` stays compatible | `OrderExpireTimeIntegrationTest#queryApiOrderHasNoTifTimestamp` (JSON has no key). `LiquibaseMigrationIntegrationTest#ordersHasNoTifTimestampColumn` (column absent, index present; the context starts with `ddl-auto: validate`). `OrderMessageCompatibilityTest` (oms-contracts, 3/3). The generated query `OrderDto` has no `tifTimestamp` | PASS |
| AC-10 | The detail panel shows Expire Time and no TIF Timestamp | `DetailPanel.test.tsx` › `showsExpireTimeAndNoTifTimestamp` (`evidence/oms-ui-1.log`, 384/384 passed). It checks Expire Time in Order Details, and that the Timing section, once opened, has no TIF Timestamp even when the payload still carries it. The test failed before the change | PASS |

## Goal Assessment

The Goal had three parts:

- **One of `tifTimestamp` and `expireTime` is redundant, and `tifTimestamp` is probably not
  needed.** Done. `tifTimestamp` was never written, and it is now gone from the entity, the table,
  the query API and the UI. It stays in the Avro `OrderMessage` only as a deprecated, always-null
  field, because P-04 forbids removing Avro fields. A later schema version can drop it (see
  Follow-ups).
- **A timestamp that says when an order may be expired and/or closed.** Done. `expireTime` now has
  that meaning.
  - **Expiry:** every LIVE or UNACK order is expired once its `expireTime` passes, whatever its time
    in force. The TIF-specific expiry queries are gone.
  - **Close:** the proposal kept closing a finished order at the next end of day (an approved
    decision). `expireTime` adds to it: an EXP order whose `expireTime` is at or before the cutoff
    is closed by that end of day, even if the poll expired it after the cutoff (design D5).
  - A filled GTC order still closes the same evening, not after 365 days, which is the intended
    reading of "and/or closed".
- **Every order has an expire time calculated from its time in force.** Done.
  - New client orders get it in the create pipeline, and market orders get it in placement.
  - Existing orders get it from the startup backfill.
  - GTC orders get a configurable maximum lifetime (365 days by default), as approved.
  - GTD orders without a usable expiry are refused, as approved.

**Gaps and deliberate limits:**

- There is no trading calendar.
- Session-bound times in force expire at the end-of-day cutoff, not at their session.
- A market order is not capped at its client order's expiry.
- A rare race between the backfill and a concurrent command can leave an order without an expiry
  until the next restart. This is documented in the knowledge base and in design.md Risks.

None of these contradicts the goal as stated.

## Policy Review

Answered against `git diff $(git merge-base main HEAD)`, restricted to this ticket's files. The tree
also holds a peer session's uncommitted SPEC-0087 and SPEC-0088 changes. Both policy-check warnings
(R07 for oms-streaming-service, R10 for oms-exchange-simulator/build.gradle) come from those
changes, not from this ticket.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-contracts/src/main/openapi/{oms-query-api,oms-cmd-api}.yml` and `avro/OrderMessage.avsc` changed. The policy check passes |
| P-02 | Specification before code, generated models only | PASS | Contracts changed first (T-1) and were regenerated with a clean build. No hand-written DTOs |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` was edited |
| P-04 | Contracts evolve compatibly | PASS | Avro: only `doc` attributes were added, and no field was removed. `OrderMessageCompatibilityTest` passes. The query API's removal of `tifTimestamp` is marked **BREAKING** in the approved proposal and versioned: `oms-query-api.yml` `info.version` 2.11.0 → 3.0.0 (independent review finding 1), with a breaking note in `domain/interfaces/query-api.md`. Its consumer, oms-ui, is updated. The command API changed its description only |
| P-05 | Every state change is recorded in the event log | PASS | Expiries and closes go through the lifecycle pipeline (EXP and CLOSE events, asserted in `EndOfDayIntegrationTest`). `expireTime` is set before NEW_ORDER is appended, so the snapshot carries it. The backfill fills in a missing non-state value without an event, as the 023 backfill did (design D3) |
| P-06 | Kafka only through the transactional outbox | PASS | There is no new publish path. `OrderMessageMapper` now sets the deprecated field to null explicitly; it has no default, and the outbox relay dead-lettered messages without it (found and fixed in T-8) |
| P-07 | Schema changes through new Liquibase changesets | PASS | The new `025-drop-tif-timestamp.yaml` is included last. Files 001–024 are untouched |
| P-08 | Concurrency and idempotency are explicit | PASS | Expiry and close keep deterministic `EXP-` and `EOD-` command ids (a second run adds no event, asserted). The backfill updates only `where expire_time is null` and leaves `tx_nr` alone (asserted). Its race with a concurrent save is documented |
| P-09 | Commands and queries stay separate | PASS | The query API only loses a field. The backfill is off in the `query` profile (`application-query.yml`) |
| P-10 | State transitions go through the state machine and task pipeline | PASS | `AssignExpireTimeTask` is a pipeline task (250). Expiry dispatches `OrderExpireCmd` through `CommandDispatcher`, and the state machine is unchanged |
| P-11 | Layering and conventions | PASS | The policy, task and runner are in the service layer and queries are in `OrderRepository`. Lombok `@RequiredArgsConstructor` is used and MapStruct mappers are updated |
| P-12 | Jackson 3 only | N/A | No JSON binding code was added |
| P-13 | Errors and validation follow the framework specs | PASS | The GTD rules use `ValidateOrderTask` → `markValidationFailed`, through the existing refused path (REST 400, `CommandResult` FAILED). The messages name `expireTime` |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC maps to passing tests (table above). The tests were seen red before the implementation: Liquibase column present, DetailPanel showing TIF Timestamp, compile-time for the new classes |
| P-15 | Observability | PASS | The existing `oms.end-of-day.orders` and `failures{step}` counters and per-order logs cover the new expiries. The backfill logs its count. Pipeline spans include the new task |
| P-16 | Security | PASS | No secrets. Client `expireTime` is validated for GTD and ignored otherwise |
| P-17 | Simplicity and dependencies | PASS | One policy class, one task and one runner. Two queries replace two, and one is added for D5. No new dependency or build change from this ticket |
| P-18 | Modules build standalone | PASS | `./gradlew check` passed for oms-contracts and every consumer (oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service), and oms-ui passed npm test and check |
| P-19 | Documentation follows behaviour | PASS | Updated `capabilities/order-expiry-and-close.md` (new "Expire time" section, schedules, configuration, known gaps), `domain/model/order.md`, `domain/model/domain-model.md` and `domain/concepts/order-lifecycle.md`. `okf-check` reports 0 errors |

## Independent Review

The spec-reviewer agent's first verdict was **NOT MET**, with six findings. Each was resolved, the
ticket was reopened to implement (tasks T-16 to T-19), and verify was run again.

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | blocking | P-04: the query API removed `tifTimestamp` without a version bump | Fixed (T-16). `info.version` is now 3.0.0, and design.md and the query-api KB page record it |
| 2 | major | AC-5: the "no event appended" assertion was too weak to fail when an event was written | Fixed (T-17). The test compares the total `order_events` count before and after each refused request |
| 3 | major | AC-6: the end-to-end test only covered the inheriting case, not "DAY market order under a GTC client" | Fixed (T-17). `OrderPlaceIntegrationTest#marketOrderExpireTimeFollowsItsTimeInForce` now places a DAY market order under a GTC client and asserts the DAY cutoff |
| 4 | minor | The backfill can race a concurrent save of the same order, leaving it without an expiry until the next restart | Accepted. It is in design.md Risks, the KB known gaps and Follow-ups. The window is startup only, and the next start fills it |
| 5 | minor | Stale "GTD expiry" wording in `Role` javadoc and two KB pages | Fixed (T-18): "expiry poll" |
| 6 | minor | `TwoInstanceIntegrationTest` used a 2-second GTD margin, which can flake | Fixed (T-17): 5 seconds |

## Automated Evidence

`evidence/last-run.json`, run at 2026-12-03T06:41:23Z, result **pass**, fingerprint
`b7fab0270174863e`. This is the run after the review fixes; the first run, at 06:12:27Z, also
passed.

- **Modules:** oms-contracts, oms-core, oms-streaming-service, oms-exchange-simulator,
  oms-price-service, oms-ui, oms-knowledge-base.
- **Policy check:** PASS, with 0 errors and 2 warnings. Both warnings come from the peer session's
  changes (see Policy Review).
- **Commands:**
  - oms-contracts `./gradlew check`: exit 0, 2 s.
  - oms-core `./gradlew check`: exit 0, 881 s, 1026 tests.
  - oms-streaming-service `./gradlew check`: exit 0, 61 s.
  - oms-exchange-simulator `./gradlew check`: exit 0, 129 s.
  - oms-price-service `./gradlew check`: exit 0, 17 s.
  - oms-ui `npm test`: exit 0, 19 s, 384/384.
  - oms-ui `gradlew check`: exit 0, 32 s.

## Follow-ups

- Drop `OrderMessage.tifTimestamp` in a new Avro schema version, once consumers have moved off it
  (P-04 forbids removing it in place).
- Consider capping a market order's `expireTime` at its client order's (design D6), together with
  cascading a client order's expiry to its children.
- Expire session-bound times in force at their session, once a trading calendar or venue sessions
  exist.
- Close the backfill race (review finding 4): for example, take the expire time in the same
  transaction as the order save, or rerun the backfill on a schedule.
- The spec hook blocks module edits across sessions while any autopilot ticket is before its plan
  gate. SPEC-0089's autopilot blocked SPEC-0088 this way. Already a follow-up of SPEC-0088.

## Verdict

Verdict: GOAL MET
