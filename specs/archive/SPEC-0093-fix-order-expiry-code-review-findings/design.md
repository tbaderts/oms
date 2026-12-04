# Design — SPEC-0093: Fix order expiry code-review findings

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

The expiry code SPEC-0089 committed, all in oms-core (`org.example.oms.service.endofday` unless
noted):

- **`ExpireTimePolicy`**: `expireTimeFor(tif, clientExpireTime, receivedAt)`.
  - `null`, DAY and the session-bound times in force give `nextCutoff(receivedAt)`.
  - GTD gives the client's expire time, or the GTC rule when it is null.
  - GTC gives `cutoffOn(receivedDate + gtcMaxDays)`.
  - Also `cutoffOn(LocalDate)` and `nextCutoff(Instant)`.
- **`ExpireTimeBackfill`**: an `ApplicationRunner` that fills in null `expire_time` on every row,
  one UPDATE per row. It is switched by `oms.expiry.backfill-enabled` (application.yml,
  application-query.yml).
- **`OrderExpiryService`**:
  - `expireDue(now)`, reason "Expire time reached", and `expireAtEndOfDay(cutoff)`, reason
    "Expired at end of day".
  - Both use `OrderRepository.findIdsDueToExpire(OPEN, t)`, which is
    `state in :states and expireTime <= :t`.
  - Each order gets an `OrderExpireCmd` with `text = reason` and command id
    `EXP-<orderId>-<yyyyMMdd UTC of t>`. The text becomes the order's `text` and goes into the `EXP`
    event.
- **`EndOfDayService.run(cutoff)`** expires, then closes
  `findIdsUnchangedSince(FINISHED, cutoff)`, `findIdsExpiredBy(cutoff)` and the orders it just
  expired.
- **`EndOfDayScheduler`**:
  - The cron `0 m H * * *` in the zone calls `endOfDayService.run(clock.instant())` (F3).
  - The poll calls `expireDue(clock.instant())`.
  - It parses its time with `EndOfDayTimes.parse`.
- **Create pipeline** (`OrderCreateCommandProcessor`):
  - `ValidateOrderTask` (order 100) refuses a GTD order without an expire time, or with one not
    after `clock.instant()` (F8).
  - `AssignExpireTimeTask` (order 250) sets `expireTime` from the policy, measured from
    `context.getReceivedTime() ?? clock.instant()`.
- **Place pipeline** (`OrderPlaceCommandProcessor`):
  - `ValidatePlacementTask` (order 100) checks the client order and the quantity, but not the time
    in force or the expire time.
  - `BuildMarketOrderTask` (order 200):
    - With the command's own time in force, it uses `policy.expireTimeFor(tif, client.expireTime,
      receivedAt)`, which is uncapped, and for GTD takes the client's value unchecked (F7).
    - Without one, it copies the client's time in force and expire time.
- **oms-ui** `src/services/orderTicket.ts`:
  - `TIMES_IN_FORCE = ['DAY', 'GOOD_TILL_CANCEL', 'IMMEDIATE_OR_CANCEL', 'FILL_OR_KILL',
    'AT_THE_OPENING']`.
  - `validateTicket` checks only that a given expire time is in the future.
  - `OrderEntry.tsx` holds the labels.

**Closest examples:**
- `ValidateOrderTask`'s GTD checks, for the GTC refusal.
- `ValidatePlacementTask.refuse`, for placement refusals.
- `EndOfDayIntegrationTest` and `OrderPlaceIntegrationTest`, for tests.

**KB read:** `capabilities/order-expiry-and-close.md`, `domain/model/order.md`,
`ui/order-entry.md`, and the SPEC-0089 proposal and design (D3, D5, D6).

## Approach

**1. Remove the backfill (F1, F2, F6)**
- Delete `ExpireTimeBackfill` and its `ExpireTimeBackfillIntegrationTest`.
- Remove `oms.expiry.backfill-enabled` from `application.yml` and `application-query.yml`, and
  `oms.expiry.gtc-max-days` from `application.yml`.
- Nothing writes `expire_time` except order creation.

**2. One due query that also returns why (F1, F5, F9)**
- `OrderRepository` replaces `findIdsDueToExpire` with:
  ```java
  /** An open order that is due, with what makes it due (SPEC-0093). */
  record DueOrder(String orderId, TimeInForce timeInForce, Instant expireTime) {}

  @Query("select new org.example.oms.repository.OrderRepository$DueOrder(o.orderId, o.timeInForce, o.expireTime) "
       + "from Order o where o.state in :states and (o.expireTime <= :t or o.expireTime is null "
       + "or o.timeInForce = org.example.common.model.TimeInForce.GOOD_TILL_CANCEL) order by o.id")
  List<DueOrder> findDue(Collection<State> states, Instant t);
  ```
  - A null `expire_time` on an open order can only be from before SPEC-0089. Such an order is due
    at once (F1).
  - Every open GTC order is due at once (F5).
  - The JPQL constructor expression needs the record's binary name. If Hibernate 7 rejects the `$`
    form, the record moves to its own file, `org.example.oms.repository.DueOrder`. That is a local
    naming choice.
- `OrderExpiryService`:
  - `expireDue(now)` calls `expire(findDue(OPEN, now), now, Mode.POLL)`.
  - `expireAtEndOfDay(cutoff)` calls `expire(findDue(OPEN, cutoff), cutoff, Mode.END_OF_DAY)`.
  - `reason(DueOrder, Mode)` returns the first that applies, with `tif = timeInForce != null ?
    timeInForce.name() : "DAY"`:
    1. GTC: `"GOOD_TILL_CANCEL order expired: time in force no longer supported"`
    2. `expireTime == null`: `tif + " order expired: no expire time"`
    3. END_OF_DAY: `tif + " order expired at end of day"`
    4. POLL: `tif + " order expired: expire time " + expireTime + " reached"`, where
       `Instant.toString()` is ISO-8601.
  - The command id, failure handling and metrics are unchanged. `Expiry` still returns ids.

**3. End of day at its scheduled cutoff (F3)**
- `EndOfDayTimes` gains
  `static Instant nearestCutoff(Instant t, LocalTime time, ZoneId zone)`. It takes the date of `t`
  in `zone`, builds the cutoff on the day before, that day and the day after, and returns the one
  with the smallest absolute distance to `t`.
- `EndOfDayScheduler.endOfDay()` calls
  `endOfDayService.run(EndOfDayTimes.nearestCutoff(clock.instant(), time, zone))`.
- The poll keeps `clock.instant()`.
- As a result, a run that fires at 16:59:59.990 or 17:00:00.250 uses 17:00:00.000 for the expiry
  query, the close query and the command-id date.

**4. GTC refused (F5)**
- `ValidateOrderTask`: when `timeInForce == GOOD_TILL_CANCEL`, refuse with
  `"GOOD_TILL_CANCEL is not supported: use GOOD_TILL_DATE with an expireTime"`. This runs before
  the GTD check.
- `ValidatePlacementTask`: when `command.getTimeInForce()` is GOOD_TILL_CANCEL, refuse with the
  same message, through `refuse`.
- `ExpireTimePolicy`:
  - Remove `gtcMaxDays`, its constructor parameter and its validation.
  - `GOOD_TILL_DATE` returns `clientExpireTime`, which may be null. Only a legacy row has none, and
    a new GTD is validated first.
  - `GOOD_TILL_CANCEL` throws `IllegalArgumentException("GOOD_TILL_CANCEL is not supported")`. It
    is unreachable after validation, and kept so the switch stays exhaustive.
- The OpenAPI and Avro `TimeInForce` enums are unchanged.

**5. Market order expiry capped (F7)**
- `BuildMarketOrderTask`, with `receivedAt = context.getReceivedTime() ?? clock.instant()` and
  `T = client.getExpireTime()`:
  - Command time in force GTD: `expireTime = T`.
  - Another command time in force: `own = policy.expireTimeFor(tif, null, receivedAt)`, then
    `expireTime = T == null ? own : min(own, T)`.
  - No command time in force: as today, the client's time in force and `T`.
  - Then, if `expireTime == null || !expireTime.isAfter(receivedAt)`, refuse with
    `"expireTime of client order <id> is <T or 'missing'>: the market order would expire at once"`.
    The refusal uses `context.markValidationFailed` and `TaskResult.failed`, as
    `ValidatePlacementTask.refuse` does. No market order is saved, because the create tasks follow
    this task.

**6. One instant for GTD validation (F8)**
- `ValidateOrderTask` compares against `context.getReceivedTime() != null ?
  context.getReceivedTime() : clock.instant()`.

**7. oms-ui (F5)**
- `orderTicket.ts`: `TIMES_IN_FORCE = ['DAY', 'GOOD_TILL_DATE', 'IMMEDIATE_OR_CANCEL',
  'FILL_OR_KILL', 'AT_THE_OPENING']`.
- `validateTicket`: when `t.timeInForce === 'GOOD_TILL_DATE'` and `!t.expireTime`, set
  `errors.expireTime = 'Expire time is required for Good till date'`.
- `OrderEntry.tsx` labels: replace `GOOD_TILL_CANCEL: 'Good till cancel'` with
  `GOOD_TILL_DATE: 'Good till date'`.

Classes touched: `ExpireTimePolicy`, `EndOfDayTimes`, `EndOfDayScheduler`, `OrderExpiryService`,
`OrderRepository`, `ValidateOrderTask`, `ValidatePlacementTask` and `BuildMarketOrderTask`.
`ExpireTimeBackfill` is deleted. oms-ui: `orderTicket.ts` and `OrderEntry.tsx`.

## Contract Changes

None. OpenAPI and Avro are untouched, and GOOD_TILL_CANCEL stays in both `TimeInForce` enums
(P-04). The behaviour change is that GTC is refused. It is marked BREAKING in the proposal, and its
consumers are named there: oms-ui, changed here, and any FIX or API sender of GTC.

## Data & Persistence

None.
- No changeset; 025 stays as committed (requester decision on F4).
- No entity change.
- The backfill that wrote `expire_time` at start-up is removed, so nothing writes it outside order
  creation.
- The due query adds `or expire_time is null or time_in_force = 'GOOD_TILL_CANCEL'` to a query
  already served by `idx_orders_state_expire_time`. Open orders are few, and the state prefix of
  the index still applies.

## Events & Messaging

- `EXP` events and the published `OrderMessage` carry the new `text` values.
- No new events and no schema change. They are staged through the outbox as before (P-06).
- Idempotency is unchanged: `EXP-<orderId>-<date>` and `EOD-<orderId>-<date>` command ids. With F3
  the date comes from the scheduled cutoff, so a run that fires early or late uses the same id as an
  on-time one.

## Domain, State & Orchestration

- No new states or transitions. Expiry stays `OrderExpireCmd` through the lifecycle pipeline
  (P-10).
- New validation refusals, in the existing tasks, with the existing mechanism
  (`markValidationFailed` and a failed `TaskResult`):
  - create: `"GOOD_TILL_CANCEL is not supported: use GOOD_TILL_DATE with an expireTime"`;
  - placement: the same message;
  - placement:
    `"expireTime of client order <id> is <T|missing>: the market order would expire at once"`.
- The GTD check is now against the received time. Its message is unchanged.

## Alternatives & Decisions

- **D1 — Treat null `expire_time` on an open order as due, instead of filling it in.**
  - Rejected: a fill-in at each expiry pass. It works, but it keeps a writer and a batch path for
    rows the requester said need no care.
  - Rejected: keeping the start-up backfill. That is the source of F2 and F6.
- **D2 — GTC is due by its time in force in the query**, not by rewriting its `expire_time`. It
  needs no write and no event, and the reason text can say why.
- **D3 — The nearest cutoff, not `nextCutoff(now)` or "today's cutoff".**
  - `nextCutoff` moves a run that fires late (17:00:00.250) to tomorrow.
  - "Today's date" breaks for a cutoff near midnight.
  - The nearest of three candidates handles early and late firing for any configured time.
- **D4 — Cap with min(own, client), and give a GTD child the client's time.** This replaces
  SPEC-0089 D6. `OrderPlaceCmd` has no expire time of its own, so the client's is the only GTD
  value.
- **D5 — Keep GOOD_TILL_CANCEL in the contracts.**
  - Rejected: removing it, which is BREAKING (P-04).
  - Stored events, messages and the query API still name it for orders already created.
- **D6 — Projection record, not entity loads,** for the due query. Ids plus two fields avoid
  loading open orders twice.
- No new dependencies and no build changes (P-17).

## Risks & Mitigations

- **Bulk expiry of legacy and GTC orders at the first poll after deploy.** This is the requester's
  decision, and each expiry is logged and counted (`oms.end-of-day.orders{step=expire}`). Release
  note in the KB page.
- **External GTC senders start getting rejections.** The message names the replacement, and the
  change is marked BREAKING in the proposal and in the KB.
- **The `$` record name in the JPQL constructor expression.** It is covered by the integration tests
  (AC-1, AC-5, AC-9). The fallback is a top-level record (§2).
- **Existing tests use GTC as "a long-lived open order".**
  - Mitigation: switch them to GOOD_TILL_DATE with a far expire time.
  - Their "due" fixtures become DAY or GTD with a past received time. F8 makes a GTD order with a
    past received time valid when its expire time is after that received time.

## Test Strategy

oms-core:
- Unit: `./gradlew test --tests '<class>'`.
- Integration: `./gradlew integrationTest --tests '<class>'`, extending
  `AbstractKafkaPostgresIntegrationTest` through the existing bases.
- Legacy rows with a null `expire_time` are made with
  `jdbcTemplate.update("update orders set expire_time = null where order_id = ?", id)` after
  creating the order.

oms-ui: `npm test -- --watchAll=false src/services/orderTicket.test.ts`.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `EndOfDayIntegrationTest#pollExpiresOpenOrderWithoutExpireTime` | LIVE DAY order, `expire_time` nulled by JDBC; `expireDue(now)` → state EXP, last event `EXP`, `text` = "DAY order expired: no expire time" |
| AC-2 | integration | `EndOfDayIntegrationTest#startupHasNoExpireTimeWriter` | No bean of a class in `org.example.oms.service.endofday` implements `ApplicationRunner`; `Class.forName("…ExpireTimeBackfill")` fails. A FILLED order nulled by JDBC stays null after `expireDue` and `endOfDayService.run` |
| AC-3 | unit + integration | `EndOfDaySchedulerTest#endOfDayUsesTheScheduledCutoffWhenFiredEarly`, `#…WhenFiredLate`; `EndOfDayTimesTest#nearestCutoff`; `EndOfDayIntegrationTest#endOfDayAtTheCutoffExpiresOrdersDueThen` | The clock at 16:59:59.990 or 17:00:00.250 New York gives `run(17:00:00.000)`, and around midnight and DST the nearest cutoff is chosen. An order with `expire_time` = cutoff is EXP after `run(cutoff)`; the command log has `EXP-<id>-<cutoff date>` |
| AC-4 | unit + integration | `ValidateOrderTaskTest#refusesGoodTillCancel`; `OrderPlaceIntegrationTest#placementWithGoodTillCancelIsRefused`; `OrderExpireTimeIntegrationTest#goodTillCancelOrderIsRejected` | Exact message; no order row; placement refused, no market order, client `placeQty` unchanged |
| AC-5 | integration | `EndOfDayIntegrationTest#pollExpiresOpenGoodTillCancelOrders` | A legacy LIVE GTC order, made by creating a GTD and setting `time_in_force = 'GOOD_TILL_CANCEL'` by JDBC, with `expire_time` a year ahead → EXP with the GTC text |
| AC-6 | unit (jest) | `orderTicket.test.ts` › "offers GOOD_TILL_DATE, not GOOD_TILL_CANCEL", "requires an expire time for GOOD_TILL_DATE" | `TIMES_IN_FORCE` contents; `validateTicket` error text; a GTD ticket with an expire time validates |
| AC-7 | unit + integration | `BuildMarketOrderTaskTest#capsAtClientExpireTime`, `#keepsEarlierOwnExpireTime`, `#goodTillDateTakesClientExpireTime`, `#refusesWhenClientExpireTimeHasPassed`; `OrderPlaceIntegrationTest#marketOrderExpiresNoLaterThanItsClientOrder` | The four bullets of AC-7; refused placement leaves no market order |
| AC-8 | unit | `ValidateOrderTaskTest#goodTillDateCheckedAgainstReceivedTime`, `#goodTillDateAtReceivedTimeRefused` | Context `receivedTime` R, clock R+10 s: expire R+5 s accepted; expire R refused with the existing message |
| AC-9 | unit + integration | `OrderExpiryServiceTest#reasonTexts` (new, mocks the repository and dispatcher); `EndOfDayIntegrationTest#expiryTextSaysWhy` | The four reason texts exactly. Integration: a GTD order past E has `text` "GOOD_TILL_DATE order expired: expire time <E> reached" and its EXP event carries it; an EOD-expired DAY and a no-TIF order have "DAY order expired at end of day" |

Existing tests updated, not new ACs:
- `EndOfDayIntegrationTest`: GTC fixtures become GTD or DAY.
- `ExpireTimePolicyTest` and `AssignExpireTimeTaskTest`: GTC cases become "throws" and GTD-null
  cases; the policy constructor loses `gtcMaxDays`.
- `OrderPlaceIntegrationTest`: line 115's GTC placement becomes IMMEDIATE_OR_CANCEL.
- `OrderExpireTimeIntegrationTest`: line 108's GTC case becomes the rejection.
- `EndOfDaySchedulerTest#runsTheStepsAtTheClocksInstant`: its NOW is already 17:00 New York, so it
  still holds.
- `ExpireTimeBackfillIntegrationTest`: deleted.
- `QueryProfileIntegrationTest` and `TwoInstanceIntegrationTest`: checked for backfill references
  and updated if any.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract file touched |
| P-02 | Specification before code, generated models only | n/a | No API or message change; generated `TimeInForce` used as is |
| P-03 | Never edit generated code | comply | Only hand-written classes, tests and config change |
| P-04 | Contracts evolve compatibly | comply | GTC kept in both enums; the behaviour change is marked BREAKING with its consumers in the proposal |
| P-05 | Every state change is recorded in the event log | comply | Expiries stay `OrderExpireCmd` → `EXP` event via the lifecycle pipeline; the only non-event writer of `expire_time` (the backfill) is removed |
| P-06 | Kafka only through the transactional outbox | comply | No new publishing; expiries publish through the outbox as before |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change; 025 untouched |
| P-08 | Concurrency and idempotency are explicit | comply | Deterministic command ids, now dated by the scheduled cutoff (F3); `txNr` locking unchanged; the backfill race (F2) is gone with the backfill |
| P-09 | Commands and queries stay separate | comply | Expiry stays on the command side; query profile only loses an unused property |
| P-10 | State transitions go through the state machine and task pipeline | comply | Refusals in the existing validation tasks; expiry through `OrderExpireCmd` |
| P-11 | Layering and conventions | comply | Changes in the existing tasks, service, repository; projection record in the repository |
| P-12 | Jackson 3 only | n/a | No JSON binding touched |
| P-13 | Errors and validation follow the framework specs | comply | Validation failures through `markValidationFailed`, surfaced as the existing rejection/Problem responses |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Test Strategy names a test per AC; each written red first |
| P-15 | Observability | comply | Expiry logs and counters unchanged; refusals logged at WARN with the order id |
| P-16 | Security | n/a | No secrets or entitlements; input validation tightened |
| P-17 | Simplicity and dependencies | comply | Removes a component and two properties; no dependency |
| P-18 | Modules build standalone | comply | oms-core `./gradlew check` and oms-ui `npm test` + gradle check in verify |
| P-19 | Documentation follows behaviour | comply | KB pages below updated in this ticket |

## Knowledge Base Updates

- `capabilities/order-expiry-and-close.md`:
  - GTC is withdrawn; open GTC and expire-time-less orders expire at the next poll.
  - No backfill.
  - End of day uses its scheduled cutoff.
  - The expiry texts.
  - The market order cap.
- `domain/model/order.md`: the `expireTime` rules without GTC, and the market order cap.
- `domain/concepts/order-lifecycle.md`: wherever GTC expiry or the backfill is described.
- `ui/order-entry.md`: the time-in-force list offers GTD instead of GTC, and GTD requires an expire
  time.
- `delivery/testing.md`: if it references the backfill test.
