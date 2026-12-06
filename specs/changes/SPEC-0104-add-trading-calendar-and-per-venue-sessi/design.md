# Design — SPEC-0104: Add trading calendar and per-venue sessions

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Today (all paths under `oms-core/src/main/java/org/example/oms/`):

- `service/endofday/ExpireTimePolicy.java` reads `oms.end-of-day.time` / `oms.end-of-day.zone`
  (default `17:00` / `America/New_York`). `expireTimeFor(tif, clientExpireTime, receivedAt)` returns
  the client's instant for GOOD_TILL_DATE, throws for GOOD_TILL_CANCEL, and for DAY / no TIF / IOC /
  FOK / OPG / ATC / GTX returns `nextCutoff(receivedAt)`: the first `17:00` at or after it on **any**
  calendar day. `cutoffOn(date)` and `nextCutoff(t)` are public (used by `OrderPlaceIntegrationTest`).
- `service/endofday/EndOfDayTimes.java`: `parse("H:mm")` with an error naming
  `oms.end-of-day.time`, and `nearestCutoff(t, time, zone)` (SPEC-0093 F3: a trigger that fires a
  little early or late runs for the cutoff it was scheduled for).
- `service/command/tasks/AssignExpireTimeTask.java` (create pipeline, after the id task, before the
  state) sets `expireTime` from the policy. `service/place/tasks/BuildMarketOrderTask.java` computes a
  placed market order's own expire time from the policy and caps it by its client order's (SPEC-0093
  F7); it already resolves the market order's `exDestination` (command's, else client's).
- `service/endofday/EndOfDayScheduler.java` (`@ConditionalOnProperty oms.end-of-day.enabled`, own
  `end-of-day-` thread, leader only via `Leadership.holds(Role.SCHEDULER)`) schedules **one**
  `CronTrigger("0 m h * * *", zone)` that calls `EndOfDayService.run(nearestCutoff(now))` every day,
  and the expiry poll `OrderExpiryService.expireDue(now)` every `gtd-poll-interval-ms`.
- `service/endofday/EndOfDayService.run(cutoff)`: `OrderExpiryService.expireAtEndOfDay(cutoff)`
  (`OrderRepository.findDue(OPEN, cutoff)`), then closes `findIdsUnchangedSince(FINISHED, cutoff)` ∪
  `findIdsExpiredBy(cutoff)` ∪ just-expired, each through `CommandDispatcher` with command ids
  `EXP-<orderId>-<yyyyMMdd>` / `EOD-<orderId>-<yyyyMMdd>` (idempotent re-runs). Counters
  `oms.end-of-day.orders{step}` / `oms.end-of-day.failures{step}` (`step` = `expire` | `close`),
  pre-registered at 0.
- `repository/OrderRepository.java`: `DueOrder(orderId, timeInForce, expireTime)` and the three JPQL
  queries above. `common/model/Order.java` (the JPA entity) already has `exDestination` and
  `securityExchange` columns.
- Config: `application.yml` → `oms.end-of-day.{enabled,time,zone,gtd-poll-interval-ms}`;
  `src/test/resources/config/application.yml` sets `oms.end-of-day.enabled: false`;
  `application-query.yml` disables end of day in the query profile.
- Closest examples followed: `kafka/errors/ErrorPolicyProperties` + `ErrorPolicyConfig` (a
  `@ConfigurationProperties` record validated at startup with messages naming the property);
  `EndOfDayScheduler` itself for scheduling; `OrderExpireTimeIntegrationTest` (create with an
  explicit received time, assert DB + query API) and `EndOfDayIntegrationTest` (run end of day, assert
  `EXP`/`CLOSE` events and published messages) for tests; `SecondInstance` for a restarted instance.
- Venues used by the repository's own clients: `XNAS` (`tools/api-templates/orders.http`), `XNYS`
  (`scripts/order-generator.ipynb`), `XSIM` (simulator `last-mkt`, `query-service-smoke-test.ps1`),
  empty string (oms-ui order ticket default).
- Knowledge base read: `capabilities/order-expiry-and-close.md`, `domain/model/order.md`,
  `architecture/technical-debt/technical-debt-register.md` (TD-9), `infrastructure/observability.md`,
  `framework/task-orchestrator.md`.

### Assumptions about earlier tickets (implementation order 0107 → 0106 → 0108 → 0109 → 0111 → 0102 → 0103 → **0104**)

- **A1 (SPEC-0108)**: pipelines are declared as ordered lists and `Task#getOrder()` is gone.
  `AssignExpireTimeTask` keeps its place in the create pipeline's list and `BuildMarketOrderTask` in
  the place pipeline's list; this ticket adds no task and changes no sequence. The order processors'
  `process(command, receivedTime)` entry still exists for tests (as today in
  `OrderExpireTimeIntegrationTest`); only its result type is the shared one 0108 introduces — the new
  tests read success and order id through whatever accessor that type has.
- **A2 (SPEC-0106)**: end-of-day expire/close still go through `CommandDispatcher.dispatch(command,
  CommandOrigin.scheduler(...))`, now backed by the registry. Nothing here touches the registry.
- **A3 (SPEC-0102 / SPEC-0103)**: new integration tests create orders with symbol `AAPL` and account
  `ACC-EXP` (both used by `OrderExpireTimeIntegrationTest` today), which the 0102 seed and the 0103
  limit seed cover by their own requirement ("every symbol and account the repo's tests use"). 0102
  does not validate `exDestination` / `securityExchange`, so an unconfigured venue such as `XLON`
  still reaches `AssignExpireTimeTask`.
- **A4 (SPEC-0111)**: this ticket does not change the order snapshot (no new `Order` field), so the
  0111 upcaster rule does not apply.
- **A5 (SPEC-0109)**: if 0109's architecture tests restrict package dependencies, the new package
  `service/calendar` is used by `service/endofday`, `service/command/tasks` and `service/place/tasks`
  only (service → service), which the layering rules allow.
- SPEC-0097/0098 come later and adapt the tests they touch; this ticket's tests call processors and
  services directly and read the query API through `mockMvc()` as the existing tests do.

## Approach

### Components (new package `org.example.oms.service.calendar`)

| Class | Kind | Responsibility |
|---|---|---|
| `TradingCalendarProperties` | `@ConfigurationProperties("oms.trading-calendar")` record | Raw configuration (strings / lists), no logic |
| `TradingCalendar` | immutable record | One venue: `mic`, `zone`, `endOfDay`, `nonTradingDays`, `holidays`, `earlyCloses`, `holidaysCoveredUntil`. Pure date arithmetic |
| `TradingCalendars` | immutable value, exposed as a bean | All venues + the default venue; built and **validated** by `TradingCalendars.from(properties, eodTime, eodZone)`; `everyDay(mic, time, zone)` for the implicit single venue |
| `VenueResolver` | `@Component` | Order → venue (`exDestination` → `securityExchange` → default; unconfigured → default + WARN + counter) |
| `TradingCalendarConfig` | `@Configuration @EnableConfigurationProperties(TradingCalendarProperties.class)` | `@Bean TradingCalendars` from the properties and `oms.end-of-day.time` / `zone`; a validation failure stops startup |
| `TradingCalendarMetrics` | `@Component`, `@ConditionalOnProperty(oms.end-of-day.enabled, matchIfMissing=true)` | Coverage gauge per venue (only where end of day runs, so the query instance does not publish a second copy) |

`TradingCalendar` API (all instants computed in the venue's zone):

```java
boolean isTradingDay(LocalDate date);          // weekday not in nonTradingDays and not a holiday
LocalTime endOfDayOn(LocalDate date);          // earlyCloses.get(date), else endOfDay
Optional<Instant> sessionEnd(LocalDate date);  // empty on a non-trading day
Instant nextSessionEnd(Instant t);             // first trading day d >= date(t) with sessionEnd(d) >= t
Set<LocalTime> endOfDayTimes();                // endOfDay ∪ distinct early-close times (the cron triggers)
OptionalLong coverageDays(LocalDate today);    // DAYS.between(today, holidaysCoveredUntil); empty when unset
```

`nextSessionEnd` walks day by day from the received date; it gives up with `IllegalStateException`
after 400 days (unreachable after validation, which requires at least one trading weekday).
"At or after" is inclusive, as `nextCutoff` is today (`cutoff.isBefore(t) ? next : cutoff`).

### Configuration

```yaml
oms:
  trading-calendar:
    default-venue: XNAS                  # default XNAS
    venues:
      XNAS:
        zone: America/New_York           # default venue only: falls back to oms.end-of-day.zone
        end-of-day-time: "17:00"         # default venue only: falls back to oms.end-of-day.time
        non-trading-days: [SATURDAY, SUNDAY]   # default when absent; [] = every day trades
        holidays: ["2026-01-01", "2026-01-19", ...]
        early-closes:
          - { date: "2026-11-27", time: "14:00" }
        holidays-covered-until: "2027-12-31"   # optional; drives the coverage gauge
```

- MIC keys and order venues are compared **upper-cased and trimmed** (Spring may lower-case map keys
  from some sources).
- No venues configured → `TradingCalendars.everyDay(defaultVenue, eodTime, eodZone)`: one venue, no
  non-trading days, no holidays — today's behaviour (AC-7).
- **Shipped data** lives in a new `oms-core/src/main/resources/trading-calendar.yml` (XNAS: NYSE /
  Nasdaq full holidays and early closes for 2026 and 2027, OMS end of day 17:00 and 14:00 on early
  closes, covered until 2027-12-31), imported by `application.yml`:
  `spring.config.import: optional:file:.env[.properties], optional:classpath:trading-calendar.yml`.
  `oms-core/src/test/resources/trading-calendar.yml` (comment only) **shadows** it on the test
  classpath (test resources precede main resources), so the existing tests run on the implicit
  every-day calendar and new tests configure their own calendars without shipped entries merging in.
- `docker-compose.yml`, service `oms-core`: the simulator venue `XSIM` is configured as a 24-hour,
  every-day test venue (17:00 America/New_York, `non-trading-days: []`) through
  `SPRING_APPLICATION_JSON`, so the compose stack's simulator orders keep today's expiry and end of
  day, and do not count as unknown venues (see "Load suite, smoke scripts and e2e" below).

### Validation (AC-7) — `TradingCalendars.from` throws `IllegalArgumentException` naming the property

| Condition | Message names |
|---|---|
| `zone` not a valid `ZoneId` (or missing on a non-default venue) | `oms.trading-calendar.venues.<MIC>.zone` |
| `end-of-day-time` not `H:mm` (or missing on a non-default venue) | `oms.trading-calendar.venues.<MIC>.end-of-day-time` |
| holiday / early-close date / covered-until not ISO `yyyy-MM-dd` | `…<MIC>.holidays[i]`, `…<MIC>.early-closes[i].date`, `…<MIC>.holidays-covered-until` |
| early-close time not `H:mm` | `…<MIC>.early-closes[i].time` |
| early close on a non-trading weekday or a holiday | `…<MIC>.early-closes[i].date` |
| every weekday is a non-trading day | `…<MIC>.non-trading-days` |
| venues configured but `default-venue` not among them | `oms.trading-calendar.default-venue` |
| implicit default: `oms.end-of-day.time` / `zone` invalid | `oms.end-of-day.time` / `oms.end-of-day.zone` (today's message kept) |

`EndOfDayTimes.parse` gains an overload `parse(String value, String property)`; the existing
`parse(value)` delegates with `"oms.end-of-day.time"`. The bean method throws, so the context fails
to start with that message as the root cause.

### Expire time (What Changes: "Expire time")

- `VenueResolver.resolve(String orderId, String exDestination, String securityExchange)` →
  `TradingCalendar`: first non-blank of `exDestination`, `securityExchange` (upper-cased); configured
  → that venue; blank → default venue; not configured → default venue, `log.warn("Order {} names venue
  {}, which has no trading calendar; using default venue {}", orderId, venue, default)` and counter
  `oms.trading-calendar.unknown-venue{venue}` +1. The tag value is the venue if it matches
  `[A-Z0-9]{4}` (a MIC), else `OTHER`, bounding cardinality from client input.
  `VenueResolver.venueOf(exDestination, securityExchange)` is the same resolution without the WARN
  and counter, for tagging end-of-day metrics.
- `ExpireTimePolicy`: Spring constructor `(TradingCalendars, VenueResolver)`. New method
  `expireTimeFor(TimeInForce tif, Instant clientExpireTime, Instant receivedAt, String orderId,
  String exDestination, String securityExchange)` resolves the venue and, for DAY / null /
  session-bound TIFs, returns `venue.nextSessionEnd(receivedAt)`. GOOD_TILL_DATE and the
  GOOD_TILL_CANCEL refusal are unchanged. The existing 3-argument `expireTimeFor`, `cutoffOn(date)` and
  `nextCutoff(t)` stay and mean the **default venue** (`nextCutoff` = `nextSessionEnd`), and the
  existing `ExpireTimePolicy(String time, ZoneId zone)` constructor stays as the single-venue
  convenience (`TradingCalendars.everyDay(...)`, its own `VenueResolver` on a `SimpleMeterRegistry`),
  so existing callers and tests are unchanged (AC-7).
- `AssignExpireTimeTask` calls the 6-argument method with `order.getOrderId()`,
  `order.getExDestination()`, `order.getSecurityExchange()`. Constructor unchanged.
- `BuildMarketOrderTask` calls it with the market order's id, its resolved `exDestination` (command's,
  else client's — computed once into a local and reused for the builder) and the client's
  `securityExchange`. The SPEC-0093 cap by the client order's expire time is unchanged.

### End of day per venue (What Changes: "End of day per venue")

- **Scheduler** (`EndOfDayScheduler`): Spring constructor `(EndOfDayService, OrderExpiryService,
  Leadership, Clock, TradingCalendars, @Value gtd-poll-interval-ms)`. In `start()`, for every venue
  and every time in `venue.endOfDayTimes()` it schedules `CronTrigger("0 m h * * *", venue.zone())`
  calling `endOfDay(venue, time)` — usually one trigger per venue, two for a venue with early closes.
  Same `end-of-day-` thread (pool size 1), same expiry poll. Startup log lists venue, times and zone.
- `endOfDay(TradingCalendar venue, LocalTime time)`:
  1. not leader → DEBUG, return (unchanged);
  2. `cutoff = EndOfDayTimes.nearestCutoff(clock.instant(), time, venue.zone())`;
     `date = cutoff` in the venue zone;
  3. `!venue.isTradingDay(date)` → `log.info("End of day skipped: venue {} has no session on {}",
     mic, date)`, return (AC-5);
  4. `!venue.endOfDayOn(date).equals(time)` → DEBUG "session on {} ends at {}, not {}", return (the
     17:00 trigger on an early-close day, the 14:00 trigger on a normal day);
  5. default venue → `endOfDayService.run(cutoff)`; other venue → `endOfDayService.run(mic, cutoff)`;
     a `RuntimeException` is logged as today.
- Kept for existing callers and tests: the constructor `(…, String time, ZoneId zone, long)` (single
  every-day venue), `endOfDay()` (= default venue at its regular time), `cronExpression()` and
  `zone()` (the default venue's regular trigger).
- **Services**:
  - `EndOfDayService.run(String venue, Instant cutoff)` is the per-venue run; `run(Instant cutoff)`
    stays and is `run(defaultVenue, cutoff)`. It passes the venue to
    `OrderExpiryService.expireAtEndOfDay(venue, cutoff)` and uses venue-scoped close queries.
  - `OrderExpiryService.expireAtEndOfDay(String venue, Instant cutoff)`; the existing
    `expireAtEndOfDay(cutoff)` = default venue; `expireDue(now)` (the poll) stays venue-agnostic —
    it expires any order whose own `expireTime` has passed, which already carries its venue's session
    end.
  - Both services get a `TradingCalendars` dependency (Spring constructor); their existing
    constructors stay as single-venue conveniences (`TradingCalendars.everyDay(...)` with the default
    `17:00` / `America/New_York`) so `EndOfDayServiceTest`, `OrderExpiryServiceTest` and
    `EndOfDayMetricsTest` are unchanged.
- **Scoping** (which orders belong to venue `V`): `venueExpr` =
  `upper(trim(coalesce(nullif(trim(o.exDestination), ''), nullif(trim(o.securityExchange), ''))))`.
  - `V` not the default: `venueExpr = :venue`.
  - `V` the default and other venues configured: `venueExpr is null or venueExpr not in :others`
    (blank, default and unconfigured venues — exactly the orders `VenueResolver` sends to the
    default).
  - `V` the default and the only venue: the existing unscoped queries (no behaviour change, AC-7).
  New `OrderRepository` methods (JPQL, same select lists and ordering as their unscoped siblings):
  `findDueAt(states, t, venue)`, `findDueOutside(states, t, others)`,
  `findIdsUnchangedSinceAt(states, cutoff, venue)`, `findIdsUnchangedSinceOutside(states, cutoff, others)`,
  `findIdsExpiredByAt(cutoff, venue)`, `findIdsExpiredByOutside(cutoff, others)`. A small private
  helper in each service picks the variant from the venue (`VenueScope` record: `venue`, `others`).
- `DueOrder` gains `exDestination` and `securityExchange` (the poll needs them for its metric tag);
  a 3-argument constructor (`orderId, timeInForce, expireTime`, venue fields null) stays for existing
  tests. `findDue` selects the two new fields.

### Observability (What Changes: "Observability")

| Meter | Type | Tags | Where |
|---|---|---|---|
| `oms.end-of-day.orders` | counter (existing) | `step`, **`venue`** (new) | `OrderExpiryService`, `EndOfDayService`; end-of-day runs tag the run's venue; the poll tags `VenueResolver.venueOf(...)` of the order |
| `oms.end-of-day.failures` | counter (existing) | `step`, **`venue`** | same |
| `oms.trading-calendar.unknown-venue` | counter (new) | `venue` (MIC or `OTHER`) | `VenueResolver.resolve` |
| `oms.trading-calendar.coverage.days` | gauge (new) | `venue` | `TradingCalendarMetrics`: `coverageDays(LocalDate.now(clock.withZone(zone)))`, registered only for venues with `holidays-covered-until` |

`registerMeters()` pre-registers `orders`/`failures` × `step` × every configured venue at 0. All
registrations of a meter name carry the same tag keys (Prometheus requirement). Dashboards query
`sum by (step) (...)` and keep working; `oms-overview.json` is not changed.

### Load suite, smoke scripts and e2e (brief requirement)

This ticket refuses no order (trading-hours enforcement is out of scope), so the load suite
(SPEC-0101, 500/5000 orders), `lgtm-smoke-test.ps1`, `query-service-smoke-test.ps1` and the SPEC-0110
MARKET BUY → FILLED journey keep working on any day. What changes for them is only the computed
`expireTime` (later around weekends and holidays) and when end of day runs. To keep the compose stack
exactly as today for simulator flow, `docker-compose.yml` configures `XSIM` as a 24-hour every-day test
venue (above); orders with blank venue (oms-ui default) or `XNAS`/`XNYS` follow the shipped `XNAS`
calendar (`XNYS` logs an unknown-venue WARN and falls back to it). Nothing in those scripts asserts an
expiry instant or a daily end-of-day run.

### Sequence

```mermaid
sequenceDiagram
  participant C as Create pipeline
  participant T as AssignExpireTimeTask
  participant P as ExpireTimePolicy
  participant R as VenueResolver
  participant K as TradingCalendar
  C->>T: execute(context)
  T->>P: expireTimeFor(tif, clientExp, receivedAt, orderId, exDest, secEx)
  P->>R: resolve(orderId, exDest, secEx)
  R-->>P: calendar (WARN + counter if unknown)
  P->>K: nextSessionEnd(receivedAt)
  K-->>T: expireTime
  Note over C: unchanged: state, persist, event, outbox
  participant S as EndOfDayScheduler
  participant E as EndOfDayService
  S->>S: cron(venue, time) fires; nearestCutoff; trading day? time matches?
  S->>E: run(venue, cutoff)
  E->>E: expire + close orders scoped to venue
```

## Contract Changes

None — no OpenAPI or Avro change. `expireTime`, `exDestination` and `securityExchange` already exist
in the command, query and Avro models; their meaning does not change, only the value computed for
DAY / session-bound orders around non-trading days and per venue.

## Data & Persistence

None — no schema change and no Liquibase changelog. The venue is derived from the existing
`exDestination` / `securityExchange` columns at query time (decision D2). Stored `expireTime`s are
never recomputed (AC-6). The new JPQL queries filter on an expression over two unindexed columns
inside queries that already filter by `state` (and `expireTime` / an `order_events` subquery), run
once per venue per day; no index is added.

## Events & Messaging

No new events, topics or Avro fields. `EXP` and `CLOSE` events and their outbox `OrderMessage`s are
produced exactly as today (`OrderExpireCmd` / `OrderCloseCmd` through `CommandDispatcher` and the
lifecycle pipeline), only at the order's venue's end of day. Command ids stay
`EXP-<orderId>-<yyyyMMdd(UTC of cutoff)>` and `EOD-<orderId>-<yyyyMMdd>`: an order belongs to exactly
one venue, so two venue runs never dispatch for the same order with the same cutoff day, and a repeated
run of one venue is refused as a duplicate as today (P-08).

## Domain, State & Orchestration

- No state machine change: EXP and CLOSE transitions are the existing ones, reached through the
  existing lifecycle pipeline.
- No pipeline change: `AssignExpireTimeTask` and `BuildMarketOrderTask` keep their positions
  (SPEC-0108 declaration untouched); only the value they compute changes.
- No new validation rule or refusal: an unknown venue falls back to the default venue (approved
  proposal decision). The only new error path is a startup failure on an invalid calendar, an
  `IllegalArgumentException` naming the property (as `ErrorPolicyProperties` does).
- A placed market order whose own (venue) expire time would be after its client order's is still
  capped; one whose expire time is not after receipt is still refused with the existing message.

## Alternatives & Decisions

- **D1 — Schedule: one cron per (venue, distinct end-of-day time) + a calendar guard at fire time.**
  Chosen because it keeps the existing `CronTrigger` / `nearestCutoff` mechanism and its tests, makes
  "the trigger fires on a holiday and does nothing, with an INFO log" (AC-5) literal, and handles early
  closes with a second trigger per venue. *Rejected:* a custom Spring `Trigger` whose
  `nextExecution` computes the next session end from the calendar — fewer firings, but it never fires
  on a holiday (AC-5's observable becomes indirect), replaces a tested mechanism with new
  scheduling code, and needs care around DST and missed executions that `CronTrigger` already has.
  *Rejected:* one global cron that loops over venues — cannot serve venues with different cutoffs.
- **D2 — Venue derived at query time from `exDestination` / `securityExchange`, no `venue` column.**
  *Rejected:* a nullable `orders.venue` column (new changelog, entity field, snapshot change and a
  0111 upcaster, backfill of open orders) — more moving parts for the same answer, since both
  columns are immutable on an order. Trade-off accepted: an order whose unconfigured venue is later
  configured moves to that venue's end-of-day run (its stored `expireTime` stays as computed;
  operations configure venues before sending orders to them).
- **D3 — Calendar in configuration, shipped in a separate `trading-calendar.yml`**, shadowed by an
  empty test copy. *Rejected:* data inline in `application.yml` — Spring merges map entries across
  property sources, so test calendars would inherit shipped holidays and early closes (2026-12-24 is a
  real early close and would break AC-1's 17:00). *Rejected:* a database table / admin API — out of
  scope per proposal.
- **D4 — Keep single-venue constructors and the default-venue methods** (`ExpireTimePolicy(String,
  ZoneId)`, `expireTimeFor(3 args)`, `nextCutoff`, `EndOfDayService.run(Instant)`,
  `expireAtEndOfDay(Instant)`, the scheduler's old constructor / `endOfDay()` / `cronExpression()`,
  the services' old constructors, `DueOrder`'s 3-arg constructor). They are the single every-day venue
  of AC-7 and let every existing end-of-day and expiry test run unchanged. *Rejected:* changing the
  signatures and editing ~10 existing test classes, which would weaken AC-7's "pass unchanged".
- **D5 — Unknown venue metric tag bounded** to MIC-shaped values or `OTHER`, because the value is
  client input.
- **D6 — Compose configures `XSIM` as a 24-hour test venue** via `SPRING_APPLICATION_JSON` (environment
  variable map keys are ambiguous for nested keys like `end-of-day-time`). *Rejected:* shipping `XSIM`
  in `trading-calendar.yml` — the proposal ships no second venue in the product.
- No new dependency, no build change (P-17): `spring-boot` configuration binding, Micrometer and
  `java.time` only; `ApplicationContextRunner` comes with `spring-boot-test`, already on the test
  classpath.
- **Changed during implementation** (small, no AC or policy change):
  - AC-6's test runs the calendars the other way round: the `SecondInstance` is the instance
    *without* the 2026-12-25 holiday (it gets an XNAS calendar whose only holiday is a date 40 days
    from now) and creates both orders; the test's own context, which has the holiday, is the
    restarted instance that reads them and runs the expiry poll. Because the two integration test
    classes share one context with the holiday configured, and a GTD order's client `expireTime`
    must lie in the future, which a fixed date cannot guarantee.
  - The `H:mm` parsing with a property name is `TradingCalendars.parseTime(value, property)`, not an
    `EndOfDayTimes.parse(value, property)` overload; `EndOfDayTimes.parse(value)` delegates to it, so
    `service.endofday` depends on `service.calendar` and not the other way round (no package cycle).
  - The venue scoping is one package-private record `VenueScope` in `service.endofday`, shared by
    both services, instead of a private helper in each. The repository's three query texts are
    interface constants, so each scoped variant is its unscoped sibling plus one clause.
  - The shipped calendar also has the 2026-12-24 early close (NYSE closes at 13:00 on Christmas Eve
    2026), so it lists three early closes.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Test classpath shadowing of `trading-calendar.yml` fails (e.g. IDE ordering) → existing ITs see real holidays | `ShippedTradingCalendarTest` reads the main file by path; `TradingCalendarTestClasspathTest` (unit, `@SpringBootTest`-free: loads `classpath:trading-calendar.yml` and asserts it binds to no venues) fails loudly if shadowing breaks |
| DST: session end in a zone across a DST switch | All arithmetic via `ZonedDateTime.of(date, time, zone)`; unit cases on 2026-03-08 / 2026-11-01 (US) and 2026-03-29 (Zurich) |
| A missing / stale holiday list | Coverage gauge (AC-8) → SPEC-0100 alert |
| Typo'd venue on orders silently uses XNAS | WARN with order id + counter (AC-3) → SPEC-0100 alert |
| Two triggers on early-close venues double-run | Step 4 of the guard runs only the trigger whose time equals that day's end of day; command-id dedup as a backstop |
| Prometheus rejects meters with inconsistent tag keys | Every registration/increment of the two existing counters passes both `step` and `venue` (`EndOfDayMetricsTest` + new venue-tag test) |
| Empty-string `exDestination` from oms-ui treated as a venue | `nullif(trim(..), '')` in JPQL and `isBlank()` in `VenueResolver`; covered by a resolver unit case |

## Test Strategy

New tests are created test-first. Integration tests extend the named base classes
(`AbstractKafkaPostgresIntegrationTest` via `AbstractOrderTreeIntegrationTest` /
`AbstractFillFlowIntegrationTest`) and set their calendars with
`@TestPropertySource(properties = {"oms.trading-calendar.default-venue=XNAS",
"oms.trading-calendar.venues.XNAS.zone=America/New_York", ...})`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `TradingCalendarTest#nextSessionEndSkipsWeekendAndHoliday` | XNAS 17:00 NY, Sat/Sun off, holiday 2026-12-25: 12-24T10:00 → 12-24T17:00; 12-24T17:30 → 12-28T17:00; 12-26 (Sat) → 12-28T17:00; exactly 17:00 → same day |
| AC-1 | integration | `TradingCalendarIntegrationTest#dayOrderExpiresAtTheNextTradingSessionEnd` | DAY orders with `exDestination=XNAS` created via the create processor with those received times: `expireTime` in `orders`, in `GET /api/query/orders/{id}` and in the `NEW_ORDER` `order_events` snapshot equals 12-24T17:00 / 12-28T17:00 / 12-28T17:00 New York |
| AC-2 | unit | `TradingCalendarTest#earlyCloseEndsTheSessionEarly` | early close 14:00 on 2026-11-27: 10:00 → 11-27T14:00; 15:00 → 11-30T17:00 |
| AC-2 | integration | `TradingCalendarIntegrationTest#earlyCloseSetsTheExpireTime` | same two orders through the create pipeline; persisted and queried `expireTime` |
| AC-3 | unit | `VenueResolverTest#resolvesExDestinationThenSecurityExchangeThenDefault` | XSWX via exDestination, via securityExchange only, none → XNAS, blank string → XNAS, lower-case `xswx` → XSWX |
| AC-3 | unit | `VenueResolverTest#unknownVenueFallsBackWithWarnAndCounter` | `XLON` → XNAS calendar; `oms.trading-calendar.unknown-venue{venue=XLON}` = 1; WARN (Logback `ListAppender`) contains order id and `XLON`; non-MIC input tagged `OTHER` |
| AC-3 | integration | `TradingCalendarIntegrationTest#venueDecidesTheCutoff` | XNAS + XSWX (17:30 Europe/Zurich): four DAY orders at the same received instant — (a), (b) get the next XSWX cutoff; (c), (d) the next XNAS cutoff; counter `venue=XLON` incremented |
| AC-4 | integration | `PerVenueEndOfDayIntegrationTest#eachVenuesEndOfDayTouchesOnlyItsOrders` | LIVE DAY + FILLED order at XSWX and at XNAS, all due; `endOfDayService.run("XSWX", cutoff)` → only XSWX orders have `EXP`/`CLOSE` events and published `OrderMessage`s; XNAS orders unchanged (state, no new events); `oms.end-of-day.orders{step=expire,venue=XSWX}` and `{step=close,venue=XSWX}` counted; then `run(cutoff)` (XNAS default) expires and closes the XNAS orders |
| AC-4 | unit | `EndOfDayServiceVenueTest#runForANamedVenueUsesScopedQueries` / `#defaultVenueRunExcludesOtherVenues` / `#singleVenueUsesUnscopedQueries` | repository variant chosen per venue (`…At(XSWX)`, `…Outside([XSWX])`, unscoped) and counters tagged with the venue |
| AC-5 | unit | `VenueEndOfDaySchedulerTest#noRunOnHolidayOrWeekendThenRunsOnNextTradingDay` | clock at 2026-12-25T17:00 NY and 2026-12-26T17:00 NY: `endOfDay(XNAS, 17:00)` never calls `EndOfDayService`, INFO log "XNAS has no session on 2026-12-25" / "…2026-12-26"; at 2026-12-28T17:00 NY it calls `run(2026-12-28T22:00Z)` |
| AC-5 | unit | `VenueEndOfDaySchedulerTest#earlyCloseRunsOnlyAtTheEarlyTime` / `#schedulesOneTriggerPerVenueAndTime` | 14:00 trigger runs on 11-27, 17:00 trigger skips it; 14:00 trigger skips a normal day; triggers per venue in each venue's zone; runs on the `end-of-day-` thread; follower runs nothing |
| AC-6 | integration | `TradingCalendarIntegrationTest#storedExpireTimeSurvivesACalendarChange` | DAY order created on the main context (implicit every-day calendar) received 2026-12-25T10:00 NY → `expireTime` 12-25T17:00; a `SecondInstance` started with XNAS holiday 2026-12-25 reads the same `expireTime`, its `OrderExpiryService.expireDue(expireTime − 1 s)` leaves the order open and `expireDue(expireTime + 1 s)` expires it (`EXP` event); a GTD order created on the second instance with a client `expireTime` on a configured holiday (a date 30 days from now, set in its overrides) keeps the client's `expireTime` |
| AC-6 | unit | `ExpireTimePolicyVenueTest#goodTillDateIgnoresTheCalendar` | GTD on a holiday returns the client instant; GOOD_TILL_CANCEL still throws |
| AC-7 | unit | `TradingCalendarConfigTest#invalidCalendarFailsStartupNamingTheProperty` (`ApplicationContextRunner` with `TradingCalendarConfig`) | each of: unknown zone, `end-of-day-time: 5pm`, `default-venue: XLON` not configured, early close on a Saturday and on a holiday, all weekdays off → context failed, root-cause message contains the property path |
| AC-7 | unit | `TradingCalendarConfigTest#noVenuesGivesAnEveryDayDefaultVenue` | no `oms.trading-calendar` properties, `oms.end-of-day.time=16:30`, `zone=Europe/Zurich` → one venue `XNAS`, every day (incl. Sat 2026-12-26 and 12-25) a trading day, session end 16:30 Zurich |
| AC-7 | unit + integration (existing, unchanged) | `ExpireTimePolicyTest`, `EndOfDayTimesTest`, `EndOfDaySchedulerTest`, `EndOfDayServiceTest`, `OrderExpiryServiceTest`, `EndOfDayMetricsTest`, `AssignExpireTimeTaskTest`, `BuildMarketOrderTaskTest`, `EndOfDayIntegrationTest`, `OrderExpireTimeIntegrationTest`, `OrderPlaceIntegrationTest`, `OrderTreeRippleIntegrationTest`, `EventMetadataIntegrationTest`, `OrderFlowMetricsIntegrationTest` | pass with no source change (verify: `git diff` shows none of them modified) |
| AC-7 | unit | `ShippedTradingCalendarTest#shippedCalendarIsValid` / `TradingCalendarTestClasspathTest#testClasspathHasNoShippedVenues` | `src/main/resources/trading-calendar.yml` binds and validates (XNAS, holidays 2026-12-25, 2027-01-01, early close 2026-11-27 14:00, covered until 2027-12-31); the test classpath's copy configures no venue |
| AC-8 | unit | `TradingCalendarMetricsTest#coverageGaugeReportsDaysRemaining` | XNAS covered until 2027-12-31, clock 2027-12-01 → `oms.trading-calendar.coverage.days{venue=XNAS}` = 30; venue without `holidays-covered-until` has no gauge |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract change |
| P-02 | Specification before code, generated models only | n/a | No API or message change; no hand-written model |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` touched |
| P-04 | Contracts evolve compatibly | n/a | No OpenAPI / Avro diff |
| P-05 | Every state change is recorded in the event log | comply | Expire and close still go through `CommandDispatcher` → lifecycle pipeline → `OrderEventAppender`; `expireTime` is set before the `NEW_ORDER` event and lands in its snapshot (AC-1 asserts it) |
| P-06 | Kafka only through the transactional outbox | comply | `EXP`/`CLOSE` messages via the existing outbox path; no `KafkaTemplate` added |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change (D2) |
| P-08 | Concurrency and idempotency are explicit | comply | Unchanged per-order command ids for `EXP`/`EOD`; an order belongs to one venue, so venue runs never collide; `ConcurrencyFailureException` handling unchanged; leader-only scheduling unchanged |
| P-09 | Commands and queries stay separate | comply | Query API untouched; end of day writes through commands |
| P-10 | State transitions go through the state machine and task pipeline | comply | No new transitions; expire time still set in `AssignExpireTimeTask` / `BuildMarketOrderTask` inside their pipelines |
| P-11 | Layering and conventions | comply | New `service.calendar` package; config record + `@Configuration` like `ErrorPolicyProperties`/`ErrorPolicyConfig`; constructor injection; repository JPQL methods next to their siblings |
| P-12 | Jackson 3 only | n/a | No JSON binding code |
| P-13 | Errors and validation follow the framework specs | comply | No new API error; invalid configuration fails startup with a message naming the property; no swallowed exceptions (scheduler logs failures as today) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC mapped above; unit + Testcontainers integration tests written before the code |
| P-15 | Observability | comply | `venue` tag on end-of-day counters, unknown-venue counter, coverage gauge; WARN with order id for unknown venue; INFO for skipped non-trading days |
| P-16 | Security | comply | No secrets; client-supplied venue is normalised and its metric tag bounded (D5) |
| P-17 | Simplicity and dependencies | comply | No dependency or build change; no schema; reuses cron/`nearestCutoff`; decisions D1–D6 recorded |
| P-18 | Modules build standalone | comply | oms-core only (plus root `docker-compose.yml`); `./gradlew check` in oms-core |
| P-19 | Documentation follows behaviour | comply | Pages below updated in this ticket |

## Knowledge Base Updates

- `oms-knowledge-base/capabilities/order-expiry-and-close.md`: expire time = end of the venue's next
  trading session; venue resolution and fallback; per-venue end of day (skips non-trading days, early
  closes); `oms.trading-calendar.*` configuration and validation; remove "No trading calendar".
- `oms-knowledge-base/domain/model/order.md`: `expireTime` rule names the venue calendar; venue =
  `exDestination` → `securityExchange` → default.
- `oms-knowledge-base/architecture/technical-debt/technical-debt-register.md`: TD-9 closed by
  SPEC-0104 (remaining gaps: trading-hours enforcement, calendar from an external source).
- `oms-knowledge-base/infrastructure/observability.md`: `venue` tag on `oms_end_of_day_*`,
  `oms_trading_calendar_unknown_venue_total`, `oms_trading_calendar_coverage_days`.
- `oms-knowledge-base/infrastructure/local-docker-stack.md`: `XSIM` is configured as a 24-hour test
  venue in compose.
- `oms-knowledge-base/capabilities/order-sla-monitoring.md`: only if it lists the end-of-day meter
  tags (add `venue`).
