# Verification — SPEC-0103: Add pre-trade limits per account

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Test reports: `oms-core/build/test-results/{test,integrationTest}/TEST-*.xml` from the `./gradlew check`
of the last `spec verify` (`evidence/oms-core-1.log`). Every class below: 0 failures, 0 errors, 0 skipped.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | qty 1,001 over a 1,000 limit refused, nothing written; 1,000 accepted | `PreTradeLimitIntegrationTest#orderQuantityAboveLimitIsRefusedAndExactLimitAccepted` (400, `FAILED`, exact message naming the account and the maximum order quantity limit; no orders / order_events / outbox rows; 1,000 → 201); `PreTradeLimitRulesTest#maxOrderQty_refusesAboveAndAcceptsEqual` | PASS |
| AC-2 | 1,000 @ 100.01 refused on notional; STOP 1,000 @ stopPx 100.00 accepted | `PreTradeLimitIntegrationTest#orderNotionalAboveLimitIsRefusedAndStopValuedAtStopPx`; `PreTradeLimitServiceTest#checkPriceUsesPriceForLimitAndStopLimitAndStopPxForStop` | PASS |
| AC-3 | second order refused on exposure while the first is open; accepted after cancel / full fill | `PreTradeLimitIntegrationTest#openExposureRefusesUntilFirstOrderCancelled` (first → CXL), `#openExposureReleasedWhenFirstOrderFilled` (first → FILLED) | PASS |
| AC-4 | partial fill 600 leaves 40,000; 1,000 @ 100 accepted (140,000) | `PreTradeLimitIntegrationTest#partialFillReducesExposure` (asserts `sumOpenExposure` 40,000 then 140,000) | PASS |
| AC-5 | MARKET valued at quote last 50 for notional and exposure; LIMIT makes no price-service request | `PreTradeLimitIntegrationTest#marketOrderValuedAtQuoteLastAndLimitOrderDoesNotAskPriceService` (notional 150,000 refusal, stored `reference_px` 50, exposure refusal 101,000 + 50,000, empty request log after a LIMIT create); `PreTradeLimitServiceTest#limitOrderNeverCallsReferencePriceSource` (`verifyNoInteractions`) | PASS |
| AC-6 | 404 / unreachable / silent price service → refused within 5 s, nothing written | `PreTradeLimitPriceServiceIntegrationTest#marketOrderRefusedWhenPriceServiceSilent` and `#marketOrderRefusedWhenPriceServiceHasNoQuote` (real client, JDK `HttpServer`, elapsed < 5 s, nothing written); `PriceServiceReferencePriceSourceTest#unreachableIsUnavailable`, `#slowAnswerTimesOutWithinFiveSeconds`, `#notFoundIsNoQuote`; `PreTradeLimitIntegrationTest#marketOrderWithoutReferencePriceIsRefused` | PASS |
| AC-7 | account without a limit record refused, nothing written | `PreTradeLimitIntegrationTest#accountWithoutLimitRecordIsRefused`; `PreTradeLimitRulesTest#accountHasLimits_refusesMissingRow` | PASS |
| AC-8 | 10 concurrent creates of 100,000 under a 150,000 limit: exactly one accepted, nine refused on exposure, stored exposure 100,000 | `PreTradeLimitConcurrencyIntegrationTest#concurrentCreatesSpendExposureOnce` | PASS |
| AC-9 | Kafka: refused the same way, command log REFUSED with the reason, acknowledged, not dead-lettered | `PreTradeLimitKafkaIntegrationTest#limitBreachOnCommandsTopicIsRefusedAckedNotDeadLettered` (no orders row, REFUSED with the limit message, committed offset past the record, nothing on `commands.oms-core.DLT` within retry-for + 2 s) | PASS |
| AC-10 | refusal counter by limit type +1 each on `/actuator/prometheus` | `PreTradeLimitIntegrationTest#refusalCounterIncrementsPerLimitType` (`oms_pretrade_limit_refusals_total{limit="order_qty"|"order_notional"|"open_exposure"}`); `PreTradeLimitRulesTest#refusalIncrementsCounterWithLimitTag` (all six tags) | PASS |
| AC-11 | market order placed from a client order not counted twice | `PreTradeLimitIntegrationTest#placedMarketOrderNotCountedTwice` (the placed child inherits LIMIT @ 100, so without the exclusion the sum would be 150,000; it stays 100,000 and a 500 @ 100 create is accepted) | PASS |

Also green: `LiquibaseMigrationIntegrationTest#accountLimitsAreAppliedAndSeededForEveryAccount` (table,
constraints, index, `orders.reference_px`, default USD limits for `load-account`, `ACC-PERF`,
`ACC-SMOKE`, `ACC-EXP`, `ACC-1`, `A1`, and as many limit rows as accounts);
`PreTradeLimitIntegrationTest#resentCreateIsStillReportedAsDuplicate`; `OrderRulesTest` (guard: all
24 rule ids have a pass and a refuse case); the snapshot upcaster tests (`SnapshotUpcastChainTest`,
`SnapshotUpcastRecipeTest`, `SnapshotUpcastIntegrationTest`) with `CURRENT` still 2.

## Goal Assessment

Goal: per-account limits for order size, notional and open exposure, so an order beyond its account
limits is refused at creation; closes C-2.

Met for creation, on both the HTTP and Kafka paths, failing closed (no limit row, no price for a MARKET
order, non-USD settlement currency against USD limits). Exposure is derived from the stored orders under
a per-account row lock, so it cannot drift from the orders and cannot be double-spent (AC-8).

Left out on purpose by the approved proposal, documented in FR-057 "Known gaps":
- `OrderReplaceCmd` raising quantity or price is not checked, so a replace can take an account past
  its limits. C-2 is fully closed only when the replace follow-up lands.
- Open MARKET orders created before deployment have no `referencePx` and count zero (approved).
- No admin API for limits; lowering a limit does not re-check open orders.

Behaviour change the requester must know: every order for an account without an `account_limit` row is
refused, and every MARKET order is refused while the price service is down or has no quote for the
symbol. The seed gives all 54 seeded accounts high USD limits, and the compose stack now starts the
price service before oms-core; the smoke scripts, load suite and oms-ui e2e journey use AAPL (in the
price service's seed) with USD or no settlement currency (tasks.md Notes, T-15).

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | No contract file added or changed; oms-core consumes the generated `marketdata.Quote`. |
| P-02 | Specification before code, generated models only | PASS | Price-service answer read as the generated `Quote`; `AccountLimit` is a JPA entity, not an API model. |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` touched. |
| P-04 | Contracts evolve compatibly | N/A | No contract change; the snapshot gains an additive nullable `referencePx` (SPEC-0111 rule, no upcast, `CURRENT` 2). |
| P-05 | Every state change is recorded in the event log | PASS | Refusals roll back; accepted creates append NEW_ORDER as before, the snapshot (whole entity via `OrderSnapshotCodec`) carries `referencePx`. |
| P-06 | Kafka only through the transactional outbox | PASS | No new publishing; the price-service client is HTTP only; ArchUnit P-06 rule green. |
| P-07 | Schema changes through new Liquibase changesets | PASS | New `028-account-limits.yaml` with rollbacks, no context; no applied changeset edited; `ddl-auto: validate` passes. |
| P-08 | Concurrency and idempotency are explicit | PASS | Per-account `SELECT … FOR UPDATE` then refresh, before the sum, held to commit (AC-8); a resent create skips the limit rules and is still caught by `uq_orders_session_cl_ord_id`; Kafka refusal acknowledged once. |
| P-09 | Commands and queries stay separate | PASS | Checks run on the command path only; query API unchanged; ArchUnit P-09 green. |
| P-10 | State transitions go through the state machine and task pipeline | PASS | No transition added; rules run inside `ValidateOrderTask`; no state writes outside tasks (ArchUnit P-10 green, exception list unchanged). |
| P-11 | Layering and conventions | PASS | Rules → `PreTradeLimitService` → repositories; constructor injection; packages `org.example.oms.{model,repository,service.limits,config}`; ArchUnit P-11 green, no allow list widened. |
| P-12 | Jackson 3 only | PASS | No `com.fasterxml.jackson.databind` import; `RestClient` uses Boot's converters. |
| P-13 | Errors and validation follow the framework specs | PASS | Refusals through `markValidationFailed` → 400 `CommandResult` `FAILED` / Kafka REFUSED; price-service failures become a `ReferencePrice` result, logged at WARN, not swallowed. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC above maps to a passing test, written before its code (tasks.md order). |
| P-15 | Observability | PASS | `oms_pretrade_limit_refusals_total{limit}`, INFO refusal log with account, clOrdId, rule, limit, attempted value; WARN with symbol and elapsed ms on price-service failure; client calls observed via `ObservationRegistry`. |
| P-16 | Security | PASS | No secrets; URL from `OMS_PRICE_SERVICE_URL`; symbol passed as a URI template variable (encoded); limits maintained only by changelog. |
| P-17 | Simplicity and dependencies | PASS | No new library, cache, retry or counter table. The R10 warning on `docker-compose.yml` (one env var, one `depends_on`) is covered by design.md Alternatives & Decisions ("No new dependency"). |
| P-18 | Modules build standalone | PASS | Code changes only in oms-core, which already depends on oms-contracts. |
| P-19 | Documentation follows behaviour | PASS | New FR-057; FR-002, FR index, UC-001, order-capture, order-lifecycle §5.3, validation-engine, price-service context, order, reference-data and glossary updated; `okf-check` 0 errors. |

## Independent Review

spec-reviewer verdict: **MET**, all eleven ACs proven, all policies PASS. Findings:

1. *minor* — `openExposure`'s "re-read under the lock" did not hold: rule 1's unlocked `findById` put the
   `AccountLimit` in the persistence context, and the locking query returned that instance unchanged.
   **Fixed**: `openExposure` now calls `entityManager.refresh(limit)` after the lock;
   `PreTradeLimitServiceTest#openExposureLocksLimitRowBeforeSumming` asserts lock → refresh → sum. Full
   `spec verify` re-run afterwards.
2. *minor* — the price-service call (≤ ~4 s) holds a pooled DB connection inside the create
   transaction; a hanging price service plus a MARKET burst could exhaust the Hikari pool. Accepted risk
   in the design; **follow-up** below, and SPEC-0101's load rerun should watch it.
3. *minor* — verification.md was the template. **Fixed** (this document).
4. *minor* — the earlier evidence log was an UP-TO-DATE `check`. **Resolved**: the final `spec verify`
   ran after the code change, so Gradle re-ran the affected tests; results cited from
   `build/test-results`.

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-05T14:10Z after the last code change (reviewer fix), result pass, fingerprint `edff92bc9444abb8`. Policy check PASS (one WARN, R10 P-17
on `docker-compose.yml`, covered by the design). Module `oms-core`: `./gradlew check` (unit, ArchUnit and
Testcontainers integration tests), exit 0 after 720 s; no failure or error in any report. `oms-knowledge-base`: no verify command;
`node tools/okf-check/okf-check.mjs oms-knowledge-base` 0 errors.

## Follow-ups

- Check limits on `OrderReplaceCmd` (raising quantity or price), to close C-2 fully.
- Move the price-service call out of the create transaction (or bound concurrent MARKET pricing), so a
  hanging price service cannot hold DB connections (reviewer finding 2).
- SPEC-0098: the AC-10 test reads `/actuator/prometheus` unauthenticated; add the ops test token when
  actuator is closed.
- An admin API for limits, and re-checking open orders when a limit is lowered (out of scope).

## Verdict

Verdict: GOAL MET
