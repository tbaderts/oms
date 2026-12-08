# Proposal — SPEC-0104: Add trading calendar and per-venue sessions

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Expiry and end of day assume every calendar day is a trading day and that there is a single venue.
Today `ExpireTimePolicy` gives every DAY order (and every session-bound time in force: IOC, FOK, at
the opening, at the close, good till crossing) the first `oms.end-of-day.time` cutoff in
`oms.end-of-day.zone` (default 17:00 America/New_York) at or after it was received.
`EndOfDayScheduler` then runs end of day at that time **every day**, weekends and holidays included
([Order Expiry and Close](../../../oms-knowledge-base/capabilities/order-expiry-and-close.md):
"No trading calendar: end of day runs every day, holidays included").

The consequences:

- A DAY order received on Friday after 17:00, or on a Saturday, Sunday or exchange holiday, expires
  at the next calendar day's 17:00 — while the venue is closed — instead of at the end of the
  venue's next trading session. The client never got a session to trade in.
- Early-close days (e.g. the day after US Thanksgiving) are not modelled: DAY orders stay "live" in
  the OMS for hours after the venue has stopped trading.
- A second venue in another time zone (e.g. SIX Swiss Exchange, Europe/Zurich) would have its DAY
  orders expired, and its finished orders closed, at the US cutoff.

This is register item **TD-9** ("No trading calendar and one end of day for the whole OMS",
`oms-knowledge-base/architecture/technical-debt/technical-debt-register.md`) and review finding
**C-6** (review 2026-12-04, ticket 10). Who it affects: traders and clients (orders expire at the
wrong time, which is a client-facing correctness issue), operations (end-of-day runs on days with no
trading), and downstream consumers of `OrderMessage` (EXP / CLOSE published at the wrong time). Doing
nothing keeps the OMS limited to one venue with incorrect expiry around every weekend and holiday.

## What Changes

- **Per-venue trading calendars** in oms-core configuration: for each venue (keyed by MIC, e.g.
  `XNAS`, `XSWX`) its time zone, its end-of-day time, its non-trading weekdays (default Saturday and
  Sunday), its holiday dates, its early-close dates (date → earlier end-of-day time), and the last
  date the holiday data covers. One venue is the **default venue**.
- **Venue of an order**: its `exDestination`, else its `securityExchange`, else the default venue. A
  venue that is not configured falls back to the default venue and is counted and logged.
- **Expire time** (`AssignExpireTimeTask` / `ExpireTimePolicy`): DAY and session-bound orders get the
  end of the **venue's next trading session** at or after receipt — skipping weekends and holidays,
  honouring early closes. GOOD_TILL_DATE (the client's instant) and the GOOD_TILL_CANCEL refusal are
  unchanged. A placed market order's expire time is computed from its own venue and is still capped
  by its client order's (SPEC-0093 rule unchanged).
- **End of day per venue**: one end-of-day run per venue, at that venue's cutoff in its zone, only on
  its trading days. Each run expires and closes only the orders of that venue. No run happens on a
  venue's non-trading day.
- **Observability**: `oms.end-of-day.orders` / `oms.end-of-day.failures` gain a `venue` tag (additive);
  a new counter for orders whose venue is not configured; a gauge of how many days of holiday data
  remain per venue, so an alert (SPEC-0100) can fire before a calendar runs out.
- **Configuration validation**: an invalid calendar (unknown zone, malformed time, default venue not
  configured, an early close on a non-trading day) stops oms-core at startup with a message naming the
  property.
- **Backward compatible defaults**: `oms.end-of-day.time` and `oms.end-of-day.zone` remain and define
  the default venue's end-of-day time and zone when it does not set its own. No API, Avro or
  `OrderMessage` change. Orders already stored keep their `expireTime`.
- Behaviour change (not a contract break): with the shipped default calendar, DAY orders received on
  a weekend or holiday expire at the next trading session's end instead of the next calendar day's.

## Scope

### In scope

- Trading-day and end-of-day-time calendar per venue, from oms-core configuration (`application.yml`
  / environment), with a shipped default calendar for the default venue.
- Venue resolution for an order (exDestination → securityExchange → default venue).
- Expire-time computation for DAY and session-bound times in force from the order's venue calendar.
- One end-of-day schedule per venue (still on the `end-of-day-` thread, still only on the scheduler
  leader, still with command-id dedup), each limited to its venue's orders.
- The metrics and validation above; tests with test-configured calendars; knowledge-base updates.

### Out of scope

- **Trading-hours enforcement**: refusing or holding orders outside a venue's session (opening
  times, pre-open, auctions). This ticket models only *when the session ends* and *which days trade*.
- **Venue / instrument reference-data validation** (refusing an order whose venue is unknown): that
  belongs to rule-based validation, **SPEC-0102**. Here an unknown venue falls back to the default.
- **Calendar from an external source** (data vendor, database table, admin API or UI for editing
  holidays). Configuration only.
- **Recomputing `expireTime` of open orders** when a calendar changes (e.g. an unscheduled closure).
  Operations can cancel or expire such orders by hand as today.
- **GOOD_TILL_DATE semantics**: a GTD order still expires at the client's instant, even if it falls
  on a holiday. GOOD_TILL_CANCEL stays unsupported (SPEC-0093).
- **Alert rules** on the new gauge and counters: **SPEC-0100**.
- **Authorization** of who may change calendars: there is no runtime change path (SPEC-0097/0098 not
  affected).
- Settlement calendars, currency holidays, trade-date / business-date assignment on executions.
- Changes to oms-exchange-simulator (it stays a single venue).

## Acceptance Criteria

All dates below are from **test-configured** calendars, not the shipped holiday data.

- **AC-1** — Given venue `XNAS` with end of day 17:00 America/New_York, weekends off and holiday
  2026-12-25 (a Friday), when DAY orders with `exDestination` `XNAS` are created at
  2026-12-24T10:00 and at 2026-12-24T17:30 New York time, then the query API and the order's
  `order_events` snapshot show `expireTime` 2026-12-24T17:00 and 2026-12-28T17:00 New York time
  respectively; and a DAY order created on Saturday 2026-12-26 also gets 2026-12-28T17:00.
- **AC-2** — Given `XNAS` with an early close at 14:00 on 2026-11-27, when DAY orders are created at
  2026-11-27T10:00 and at 2026-11-27T15:00 New York time, then their `expireTime` is
  2026-11-27T14:00 and 2026-11-30T17:00 New York time respectively.
- **AC-3** — Given `XNAS` (17:00 America/New_York, default venue) and `XSWX` (17:30 Europe/Zurich),
  when DAY orders are created at the same instant with venue `XSWX` given (a) as `exDestination`,
  (b) only as `securityExchange`, (c) not at all, and (d) as an unconfigured venue `XLON`, then (a)
  and (b) get the next `XSWX` cutoff, (c) and (d) get the next `XNAS` cutoff, and (d) increments the
  unknown-venue counter tagged `venue=XLON` and logs a WARN naming the order id and venue.
- **AC-4** — Given a LIVE DAY order and a FILLED order at `XSWX` and the same at `XNAS`, all due by
  both cutoffs, when `XSWX`'s end of day runs for its cutoff, then only the `XSWX` orders get `EXP`
  / `CLOSE` events and published `OrderMessage`s, the `XNAS` orders are unchanged, and
  `oms.end-of-day.orders{step,venue="XSWX"}` counts them; when `XNAS`'s end of day then runs, the
  `XNAS` orders are expired and closed.
- **AC-5** — Given `XNAS` with holiday 2026-12-25, when `XNAS`'s end-of-day trigger fires on
  2026-12-25 and on Saturday 2026-12-26, then no order is expired or closed by end of day (no `EXP`
  or `CLOSE` events from it), and an INFO log says that `XNAS` has no session on that date; the next
  run on 2026-12-28 expires and closes as usual.
- **AC-6** — Given an open DAY order created with `expireTime` 2026-12-25T17:00 New York time under a
  calendar without that holiday, when oms-core restarts with 2026-12-25 added as a holiday, then the
  order's `expireTime` is unchanged and the expiry poll expires it once that instant has passed; and a
  GOOD_TILL_DATE order whose client `expireTime` is on a holiday keeps that `expireTime`.
- **AC-7** — Given a calendar configuration with an unknown time zone, a malformed end-of-day time, a
  default venue that is not configured, or an early close on a non-trading day, when oms-core starts,
  then startup fails with an error naming the offending property; and given no venue calendars
  configured at all, oms-core starts with a default venue built from `oms.end-of-day.time` / `zone`
  on which every calendar day is a trading day (today's behaviour) and the existing end-of-day and expiry tests pass unchanged.
- **AC-8** — Given `XNAS` holiday data covering until 2027-12-31 and a clock at 2027-12-01, when
  `/actuator/prometheus` (or the meter registry) is read, then a gauge tagged `venue=XNAS` reports 30
  days of calendar coverage remaining.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (code, configuration, tests); oms-knowledge-base (pages below). `spec set SPEC-0104 modules oms-core,oms-knowledge-base` |
| Contracts (OpenAPI / Avro) | None. `expireTime`, `exDestination`, `securityExchange` already exist in the command, query and Avro models |
| Data (tables, migrations) | None expected; the design may add a nullable venue column to `orders` (new Liquibase changeset, P-07) if per-venue end-of-day queries need it rather than deriving the venue from `exDestination` / `securityExchange` |
| Events / Kafka topics | No new events or topics. `EXP` / `CLOSE` events and `OrderMessage`s are emitted at per-venue times instead of one global time |
| Consumers (oms-ui, downstream) | No contract change. Observable effect: DAY orders show a later `expireTime` around weekends and holidays, and EXP/CLOSE arrive per venue. Grafana panels on `oms_end_of_day_*` keep working (additive `venue` label) |
| Knowledge base | `capabilities/order-expiry-and-close.md` (expire time, scheduled steps, configuration), `architecture/technical-debt/technical-debt-register.md` (close TD-9), `domain/model/order.md` (`expireTime` rule), `infrastructure/observability` page listing metrics |

## Open Questions

The gate refuses `[open]` items, so the questions a human must confirm at approval are recorded as
`[resolved]` with an assumption and marked **(confirm at approval)**.

- [resolved] Should an order whose venue is not configured be refused, or fall back to the default
  venue's calendar? **(confirm at approval — changes order-acceptance risk semantics)** → assumption:
  fall back to the default venue, with a WARN log and a counter (AC-3). Refusing unknown venues is
  reference-data validation and belongs to SPEC-0102, which can add a rule later.
- [resolved] Which holiday data ships, and who maintains it? **(confirm at approval)** → assumption:
  `application.yml` ships the default venue `XNAS` with NYSE/Nasdaq full holidays and early closes
  for 2026 and 2027, maintained by hand by the maintainer; the coverage gauge (AC-8) is the reminder.
  No second venue is shipped; a second venue is configured only in tests until a real one arrives.
- [resolved] Is the end-of-day time the venue's market close, or the OMS's processing time after it?
  → assumption: the OMS end-of-day time per venue (as today's 17:00, an hour after the US close);
  an early close sets that day's end-of-day time directly. Cheap to reverse in configuration.
- [resolved] Where does the calendar live: configuration, or a database table with an admin API? →
  assumption: configuration (`oms.trading-calendar.*`), validated at startup. A table/admin API is a
  later ticket if operations need runtime edits.
- [resolved] Recompute `expireTime` of open orders when a holiday is added? → assumption: no (AC-6);
  stored expire times are facts on the event log, and recomputation would need a new command and
  event.
- [resolved] Does end of day close finished orders of every venue at each run, or per venue? →
  assumption: per venue (AC-4), so a venue's day is closed after its own session, not another's.
- [resolved] Keep `oms.end-of-day.time` / `zone` / `OMS_END_OF_DAY_*`? → assumption: yes, as the
  default venue's defaults (AC-7), so existing deployments and tests keep working.
- [resolved] Sequencing with siblings → assumption: implemented after SPEC-0108 (central task
  order; `AssignExpireTimeTask` keeps its place in the create pipeline) and SPEC-0102/0103 per the
  planned order; no dependency on SPEC-0097 or later tickets. SPEC-0100 should add an alert on the
  coverage gauge and unknown-venue counter introduced here.
