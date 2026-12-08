# Verification — SPEC-0104: Add trading calendar and per-venue sessions

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran and passed in the latest `spec verify` (2026-12-06T05:23Z, `./gradlew check` in
oms-core, `evidence/oms-core-1.log`). Reports: `oms-core/build/test-results/{test,integrationTest}`,
218 suites, 0 failures and 0 errors.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | XNAS holiday 2026-12-25: DAY orders at 12-24 10:00 / 17:30 and Sat 12-26 expire 12-24 17:00 / 12-28 17:00 / 12-28 17:00 in the query API and the snapshot | `TradingCalendarIntegrationTest#dayOrderExpiresAtTheNextTradingSessionEnd` (create pipeline; asserts that the `orders` row, `GET /api/query/orders/{id}` and the decoded NEW_ORDER `order_events` snapshot agree, and the instant); `TradingCalendarTest#nextSessionEndSkipsWeekendAndHoliday` | PASS |
| AC-2 | Early close 14:00 on 2026-11-27: 10:00 → 11-27 14:00, 15:00 → 11-30 17:00 | `TradingCalendarIntegrationTest#earlyCloseSetsTheExpireTime`; `TradingCalendarTest#earlyCloseEndsTheSessionEarly` | PASS |
| AC-3 | XSWX via exDestination / securityExchange gets XSWX's cutoff; none and unconfigured `XLON` get XNAS's; XLON counted and WARN-logged with the order id | `TradingCalendarIntegrationTest#venueDecidesTheCutoff` (cases a–d, counter `oms.trading-calendar.unknown-venue{venue=XLON}` +1); `VenueResolverTest#unknownVenueFallsBackWithWarnAndCounter` (WARN with order id, venue and default, via ListAppender; non-MIC input tagged `OTHER`); `VenueResolverTest#resolvesExDestinationThenSecurityExchangeThenDefault` | PASS |
| AC-4 | XSWX's end of day expires and closes only the XSWX orders, with events, published messages and `orders{step,venue=XSWX}`; XNAS's run then does XNAS | `PerVenueEndOfDayIntegrationTest#eachVenuesEndOfDayTouchesOnlyItsOrders` (Postgres + Kafka: EXP/CLOSE events, OrderMessages EXP/CLOSED on `orders`, XNAS state and event count unchanged, counter deltas; then the default run closes XNAS and leaves a still-open XSWX order alone); `EndOfDayServiceVenueTest` (4 tests: scoped / outside / unscoped queries, venue-tagged and pre-registered counters); `VenueEndOfDaySchedulerTest#anotherVenueRunsForItsOwnOrders` | PASS |
| AC-5 | The XNAS trigger on holiday 12-25 and Saturday 12-26 expires or closes nothing and logs INFO "no session"; 12-28 runs | `VenueEndOfDaySchedulerTest#noRunOnHolidayOrWeekendThenRunsOnNextTradingDay` (EndOfDayService never called; INFO "venue XNAS has no session on 2026-12-25" / "…12-26"; 12-28 → `run(2026-12-28T22:00Z)`); `#earlyCloseRunsOnlyAtTheEarlyTime`, `#schedulesOneTriggerPerVenueAndTime`, `#aFollowerRunsNothing` | PASS |
| AC-6 | A stored expireTime of 12-25 17:00 survives a restart with 12-25 added as a holiday and is expired by the poll after it passes; GTD on a holiday keeps the client's expireTime | `TradingCalendarIntegrationTest#storedExpireTimeSurvivesACalendarChange` (orders created by a `SecondInstance` without the holiday; read by the context with it; `expireDue(t−1s)` leaves the order open, `expireDue(t+1s)` gives EXP; GTD expireTime unchanged); `ExpireTimePolicyVenueTest#goodTillDateIgnoresTheCalendar` | PASS |
| AC-7 | An invalid calendar fails startup naming the property; no venues gives today's every-day behaviour and the existing tests pass unchanged | `TradingCalendarConfigTest` (5 tests: unknown zone, `5pm`, default venue `XLON` not configured, early close on a Saturday and on a holiday, bad early-close time, all days off, bad holiday and covered-until dates, non-default venue without a zone, bad `oms.end-of-day.time` / `zone`; no venues → one every-day venue from `oms.end-of-day.*`; empty JSON list binds); `ShippedTradingCalendarTest`, `TradingCalendarTestClasspathTest`. The 14 existing regression test files (tasks.md T-15) passed with `git hash-object` equal to the T-1 baseline recorded in tasks.md Notes | PASS |
| AC-8 | XNAS covered until 2027-12-31, clock 2027-12-01 → gauge `venue=XNAS` = 30 | `TradingCalendarMetricsTest#coverageGaugeReportsDaysRemaining` (and no gauge for a venue without coverage); `#venueZoneDecidesTheDate` | PASS |

## Goal Assessment

Goal: "Add a trading calendar and per-venue sessions for expiry and end of day, so orders expire
correctly on holidays and when a second venue arrives. Closes C-6 and TD-9."

It is met in spirit as well as by the letter. DAY and session-bound orders now expire at the end of
their venue's next trading session, which skips weekends and holidays and honours early closes. End
of day runs per venue in the venue's zone, only on its trading days, and touches only that venue's
orders. A second venue is a few lines of configuration, as the XSWX tests show. The shipped XNAS
calendar covers the 2026 and 2027 NYSE holidays and early closes, and a gauge warns before it runs
out. TD-9 has been moved to "Resolved" in the technical-debt register, which names C-6.

What is left out on purpose (proposal "Out of scope", also listed in the capability's Known gaps):
- no trading-hours enforcement;
- no external calendar source or runtime editing;
- no recomputation of stored expire times;
- no alert rules (SPEC-0100).

The compose stack keeps today's behaviour for simulator flow because `XSIM` is a 24-hour, every-day
test venue (`SPRING_APPLICATION_JSON`). Orders with a blank venue (oms-ui), `XNAS` or `XNYS` follow
the shipped XNAS calendar. `XNYS` logs an unknown-venue WARN, as agreed. No order is refused by this
ticket, so the load suite, the smoke scripts and the SPEC-0110 e2e journey are unaffected apart from
a later `expireTime` around weekends and holidays.

## Policy Review

Diff reviewed: `git diff 9a54f48` plus the untracked files. The SPEC-0104 changes are limited to
oms-core, oms-knowledge-base, `docker-compose.yml` and this ticket folder.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract change |
| P-02 | Specification before code, generated models only | N/A | No API or message change; no hand-written model |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` touched |
| P-04 | Contracts evolve compatibly | N/A | No OpenAPI or Avro diff |
| P-05 | Every state change is recorded in the event log | PASS | EXP/CLOSE still go through `CommandDispatcher` → lifecycle pipeline → event log; `expireTime` is set before NEW_ORDER and lands in its snapshot (AC-1 asserts it) |
| P-06 | Kafka only through the transactional outbox | PASS | No producer added; messages via the outbox (AC-4 asserts published messages); ArchUnit allow list unchanged |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change; venue derived at query time (design D2) |
| P-08 | Concurrency and idempotency are explicit | PASS | Command ids `EXP-`/`EOD-<order>-<day>` unchanged; an order belongs to exactly one venue (JPQL `VENUE` expression and `VenueResolver` apply the same rule), so venue runs never collide; leader-only scheduling unchanged |
| P-09 | Commands and queries stay separate | PASS | Query API untouched; end of day writes through commands |
| P-10 | State transitions go through the state machine and task pipeline | PASS | No new transition; the expire time is still set by `AssignExpireTimeTask` / `BuildMarketOrderTask` in their pipelines, positions unchanged |
| P-11 | Layering and conventions | PASS | New `service.calendar` package; `@ConfigurationProperties` record + `@Configuration` like `ErrorPolicyConfig`; constructor injection (`@Autowired` constructors where a convenience constructor exists); no package cycle (`service.endofday` → `service.calendar` only, after review finding 3); ArchUnit rules pass, lists not widened |
| P-12 | Jackson 3 only | N/A | No JSON binding code |
| P-13 | Errors and validation follow the framework specs | PASS | No new API error; an invalid calendar fails startup with an `IllegalArgumentException` naming the property (AC-7); scheduler failures are logged as before |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC traced above; tests were written first (red runs seen for T-6 and T-9) |
| P-15 | Observability | PASS | `venue` tag on `oms.end-of-day.orders/failures` (on every registration, so the tag keys stay consistent), `oms.trading-calendar.unknown-venue{venue}` with bounded cardinality, `oms.trading-calendar.coverage.days{venue}`; WARN with order id, INFO on skipped days |
| P-16 | Security | PASS | No secrets; a client-supplied venue is normalised and its metric tag bounded to MIC-shaped values or `OTHER` |
| P-17 | Simplicity and dependencies | PASS | No new dependency or build change. The R10 WARN on `docker-compose.yml` is the XSIM environment variable, recorded as design D6 |
| P-18 | Modules build standalone | PASS | `./gradlew check` in oms-core passes on its own |
| P-19 | Documentation follows behaviour | PASS | `order-expiry-and-close.md`, `order.md`, `technical-debt-register.md` (TD-9 resolved), `observability.md`, `order-sla-monitoring.md`, `local-docker-stack.md`; okf-check 0 errors; the stale `application.yml` comment fixed (review finding 1) |

## Independent Review

The spec-reviewer agent judged the goal **MET** and every AC PROVEN. It raised four minor findings
and one note:

1. `application.yml`: the `oms.end-of-day` comment still said "No trading calendar: daily".
   **Fixed:** the comment now describes the per-venue end of day and points to
   `trading-calendar.yml`.
2. `order-expiry-and-close.md`: two sentences ran together in the GOOD_TILL_DATE row. **Fixed.**
3. Package cycle between `service.calendar` and `service.endofday` (`TradingCalendars` used
   `EndOfDayTimes`). **Fixed:** the `H:mm` parse is now `TradingCalendars.parseTime(value, property)`.
   `EndOfDayTimes` is package-private again and delegates to it. Recorded in the design under
   "Changed during implementation".
4. `PerVenueEndOfDayIntegrationTest` did not show, against Postgres, that the default venue's run
   leaves open XSWX orders alone. **Fixed:** the test creates a due, open XSWX order before the
   XNAS run and asserts that it stays LIVE with no new event.
5. (info) `verification.md` was still the template while verify ran. Resolved by this document.

After the fixes, the affected tests and `spec verify` were re-run.

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-06T05:23:57Z, result `pass`, modules oms-core and
oms-knowledge-base, fingerprint `9f8c8695431db4f7`.
- Command: `./gradlew check` in oms-core, exit 0 after 932 s, unit and integration tests
  (`evidence/oms-core-1.log`).
- Policy check: 0 errors and 1 warning, `[R10 P-17] docker-compose.yml`, which design D6 covers.
- Separately: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 (0 errors, only
  pre-existing drift warnings).
- `docker compose config oms-core` shows `SPRING_APPLICATION_JSON` with `XSIM` and
  `"non-trading-days":[]`, and the value parses as JSON.

## Follow-ups

- SPEC-0100 (planned) should alert on `oms_trading_calendar_coverage_days{venue}` (well before 0)
  and on `oms_trading_calendar_unknown_venue_total`.
- The shipped XNAS calendar must be extended with the 2028 holidays before 2027-12-31.
- Consider configuring `XNYS` (used by `scripts/order-generator.ipynb`) as a venue, or changing the
  notebook to `XNAS`, to silence its unknown-venue WARNs. Accepted as-is for this ticket.

## Verdict

Verdict: GOAL MET
