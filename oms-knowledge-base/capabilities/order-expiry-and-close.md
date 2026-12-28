---
type: Capability
title: "Order Expiry and Close"
description: "Orders expiring when their time in force runs out, and orders being closed administratively or at end of day."
tags: [expiry, close, end-of-day, trading-calendar, venue, order-lifecycle, orders]
status: draft
updated: "2026-12-28T20:20:00Z"
maturity: "implemented"
commands: ["OrderExpireCmd", "OrderCloseCmd"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-02T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/OrderStateMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/OrderStateMachines.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/OrderExpiryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/EndOfDayService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/EndOfDayScheduler.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/ExpireTimePolicy.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/EndOfDayTimes.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/calendar/TradingCalendar.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/calendar/TradingCalendars.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/calendar/VenueResolver.java"
  - resource: "repo:oms-core/src/main/resources/trading-calendar.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/place/tasks/BuildMarketOrderTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/notice/OrderNotices.java"
---
# Order Expiry and Close

## Summary

An order whose time in force runs out becomes EXP. An order that is finished, or that operations
take out of the market, becomes CLOSED: its state does not change again. CLOSED is the only terminal
state of the order state machine (SPEC-0029).

The CLOSE event also starts the order's **retention clock** (SPEC-0052). Once it is older than
`oms.retention.closed-order-days` (30 by default), the order is archived: verified on the archive
replica, then deleted from the OMS database
([Retention and Archive](../architecture/concepts/retention-and-archive.md)).

## Expire time

Every order carries an `expireTime`: when it may be expired (SPEC-0089). The OMS computes it when
the order is created (`AssignExpireTimeTask`, from `ExpireTimePolicy`), from its time in force and
the time the command crossed the OMS boundary:

| Time in force | `expireTime` |
|---|---|
| DAY, none (FIX tag 59 defaults to DAY), IMMEDIATE_OR_CANCEL, FILL_OR_KILL, AT_THE_OPENING, AT_THE_CLOSE, GOOD_TILL_CROSSING | The end of the first session of the order's venue at or after the order was received (SPEC-0104): its venue's next trading day, skipping weekends and holidays, at that day's end-of-day time (an early close's on an early-close day) |
| GOOD_TILL_DATE | The client's `expireTime`. Kept even on a venue holiday. Required and after the time the command was received, or the create is refused (400 over REST; refused over Kafka) |
| GOOD_TILL_CANCEL | Not supported (SPEC-0093): a create or placement with it is refused with "GOOD_TILL_CANCEL is not supported: use GOOD_TILL_DATE with an expireTime". The value stays in the contracts |

- A client's `expireTime` on any other time in force is ignored and replaced.
- **The order's venue** (SPEC-0104, `VenueResolver`) is its `exDestination`, else its `securityExchange`,
  else the default venue; compared trimmed and upper case, blank means none. A venue without a
  calendar falls back to the default venue, with a WARN naming the order id and venue and the
  counter `oms.trading-calendar.unknown-venue{venue}` (tag: the MIC, or `OTHER` if the value does
  not look like one). Unknown venues are not refused.
- A stored `expireTime` is never recomputed: an open order keeps it when the calendar changes (for
  example a holiday added later), and the expiry poll expires it once it has passed.
- A market order placed without its own time in force keeps its client order's time in force and
  `expireTime`. With its own, it gets that one's, but never later than the client order's: a GTD
  market order takes the client order's `expireTime` (`OrderPlaceCmd` carries none), and any other
  takes the earlier of its own rule, from its own venue (its `exDestination`, else the client's,
  else the client's `securityExchange`), and the client's (SPEC-0093, SPEC-0104). A placement whose market order
  would expire at once (the client order is due but not yet expired by the poll) is refused with a
  message naming `expireTime`.
- Nothing fills in `expireTime` on orders stored before SPEC-0089 (SPEC-0093). An open order
  without one is due at once: the next expiry poll expires it.
- `tifTimestamp`, never set, is gone from the order, the table and the query API; it stays in the
  Avro `OrderMessage` as a deprecated, always-null field.

## Actors

- The OMS itself: the scheduled expiry and end-of-day steps.
- A venue: ExecutionReport ExecType=C arrives as `OrderExpireCmd`.
- Operations: an administrative close.

## Behaviour

Both are lifecycle actions, handled by the shared lifecycle pipeline (see
[Order Cancellation](order-cancellation.md)):

| Command | Action | From | To | Open quantity | Event |
|---|---|---|---|---|---|
| `OrderExpireCmd` | `EXPIRE` | LIVE, UNACK | EXP | closed (`leavesQty` 0), `cumQty` kept | `EXP` |
| `OrderCloseCmd` | `CLOSE` | LIVE | CLOSED | closed | `CLOSE` |
| `OrderCloseCmd` | `CLOSE` | FILLED, CXL, REJ, EXP | CLOSED | already 0 | `CLOSE` |

- **Refusals:** any other state is refused by the state machine, like an invalid cancel. Over REST
  that is 400; over Kafka it is acknowledged. A fill for an EXP or CLOSED order is refused. The
  trade happened at the venue all the same, so over Kafka that fill is kept on the command
  dead-letter topic and raises `oms-dead-letters` (SPEC-0135); the OMS cannot apply it, and an
  operator books it.
- **What stays:** the cancel state is left as it was. The reason (`text`) is kept with the event's
  command. An expiry also appends it to the order as an `EXPIRY` / INFO notice (SPEC-0094), so the
  query API, `OrderMessage` and oms-ui show why the order expired; the client's `text` is untouched.

**Scheduled steps** (`EndOfDayScheduler`, `oms.end-of-day.*`):

- **Expiry poll**, every `gtd-poll-interval-ms` (default one minute; the name is from when only GTD
  was polled): LIVE and UNACK orders that are due are expired, whatever their time in force. Due
  means their `expireTime` has passed, they have none, or they are GOOD_TILL_CANCEL orders left
  from before SPEC-0093 (`OrderRepository.findDue`).
- **End of day, per venue** (SPEC-0104): one trigger per venue and end-of-day time (its regular one
  and each early-close time), at that time in the venue's zone. When a trigger fires it runs for
  the scheduled cutoff nearest the moment it fires (`EndOfDayTimes.nearestCutoff`), so a trigger a
  few milliseconds early or late still uses that day's cutoff. It does nothing on a day the venue
  does not trade (INFO `End of day skipped: venue <MIC> has no session on <date>`), nor when that
  day's end of day is another of its times (the 17:00 trigger on an early-close day). Each run
  touches only its venue's orders: those naming the venue, and for the default venue those naming
  no other configured venue (blank, default or unconfigured):
  1. LIVE and UNACK orders due by the cutoff are expired: the DAY and session-bound orders of the
     session, and any others due.
  2. Every finished order (FILLED, CXL, REJ, EXP) whose last event is before end of day is closed,
     together with the orders this run expired and the EXP orders whose `expireTime` is at or before
     the cutoff (the poll may expire a DAY order a moment after the cutoff, before end of day runs).
     Any other order changed after the cutoff waits for the next end of day.

The expiry's `text` says why (SPEC-0093), on the EXP command and in the order's `EXPIRY` notice
(SPEC-0094, see [Order](../domain/model/order.md#notices-spec-0094)); an order without a time in force
is named DAY:

| Why | `text` |
|---|---|
| An open GOOD_TILL_CANCEL order | `GOOD_TILL_CANCEL order expired: time in force no longer supported` |
| No `expireTime` | `<time in force> order expired: no expire time` |
| End of day | `<time in force> order expired at end of day` |
| Expiry poll | `<time in force> order expired: expire time <expireTime, ISO-8601> reached` |

Each step issues the commands through the lifecycle pipeline, one transaction per order, so every
change is an event and a published `OrderMessage`. One order's failure (a concurrent command, a
database error) is logged with its id and counted in `oms.end-of-day.failures{step,venue}`; the
other orders continue, and the next run retries it. An order held behind a dead-lettered command
([Kafka Messaging](../architecture/patterns/kafka-messaging.md#held-behind-a-dead-letter), SPEC-0149) is
skipped, counted in `oms.end-of-day.skipped{step,venue}`, and picked up by the first run after its release. Applied changes are counted in
`oms.end-of-day.orders{step=expire|close,venue}` (end of day: the run's venue; the poll: the
order's venue). The command ids stay per order and day: an order belongs to one venue, so two
venues' runs never collide. Both steps run on their own thread (`end-of-day-`),
not on Spring's shared scheduler thread, which drains the outbox. The command ids are derived from the order and
the day (`EXP-…`, `EOD-…`), so a repeated run is refused. An order changed concurrently is skipped
and taken by the next run. `oms.end-of-day.enabled=false` turns the scheduler off, as the tests do.

Configuration (`application.yml`, `trading-calendar.yml` or environment):
- `oms.trading-calendar.default-venue` (default `XNAS`) and `oms.trading-calendar.venues.<MIC>`:
  `zone` (IANA), `end-of-day-time` (`H:mm`, quoted), `non-trading-days` (weekdays; absent means
  Saturday and Sunday, `[]` means every day trades), `holidays` (ISO dates), `early-closes`
  (`{ date, time }`, the OMS end of day on that date) and `holidays-covered-until` (ISO date, drives
  the gauge `oms.trading-calendar.coverage.days{venue}`). The shipped calendar,
  `oms-core/src/main/resources/trading-calendar.yml`, has XNAS (NYSE holidays and early closes for
  2026 and 2027, end of day 17:00, 14:00 on early closes, covered until 2027-12-31), maintained by
  hand. The compose stack adds `XSIM`, the exchange simulator's venue, as a 24-hour every-day test
  venue ([Local Docker Stack](../infrastructure/local-docker-stack.md)).
- An invalid calendar stops oms-core at startup with a message naming the property: an unknown
  zone, a malformed time or date, a default venue that is not configured, an early close on a
  non-trading day or holiday, or every weekday off.
- With no venues configured there is one default venue on which every day trades, from
  `oms.end-of-day.time` and `zone`: the behaviour before SPEC-0104.
- `oms.end-of-day.time` (`OMS_END_OF_DAY_TIME`): `H:mm`, for example `"16:30"`, the default
  venue's end-of-day time when it sets none. Quote it in YAML: unquoted `16:30` is read as a base-60
  number, and startup fails with a message naming the property.
- `oms.end-of-day.zone` (`OMS_END_OF_DAY_ZONE`): an IANA zone, the default venue's when it sets none.
- `oms.end-of-day.gtd-poll-interval-ms`, `oms.end-of-day.enabled`.

A pending cancel (`PCXL`) survives expiry and close. A venue's cancel reject is still recorded on
an EXP order, but refused on a CLOSED one.

The [exchange simulator](exchange-simulation.md) stops working an order once the OMS publishes it
in a final state, so an expired order gets no further fills.

## Use cases

- [UC-014 Expire and close orders at end of day](use-cases/UC-014-end-of-day.md)

## Requirements

- [NFR-001 Idempotent command handling](non-functional-requirements/NFR-001-idempotent-command-handling.md)
- [NFR-002 Optimistic concurrency on orders](non-functional-requirements/NFR-002-optimistic-concurrency.md)
- [FR-055 Expire orders when their time in force runs out](functional-requirements/FR-055-expire-orders.md)
- [FR-056 Close finished orders at end of day](functional-requirements/FR-056-close-finished-orders.md)

## Interfaces and domain

[Command API](../domain/interfaces/command-api.md), [Avro Messages](../domain/interfaces/message-api.md),
[Kafka Topics](../domain/interfaces/message-api.md); [Order State](../domain/model/order-state.md),
[Order](../domain/model/order.md).

## Detailed specifications

- [Order Lifecycle Management Specification](../domain/concepts/order-lifecycle.md) (§4.10, §4.11)

## Known gaps

- The trading calendar is configuration, maintained by hand; no data feed, no runtime edits. A
  calendar change does not recompute stored `expireTime`s (SPEC-0104).
- No trading-hours enforcement: orders are accepted outside a venue's session, and on its
  non-trading days (they expire at its next session's end).
- An order whose unconfigured venue is later configured moves to that venue's end of day.
- The simulator does not send venue expiries; the OMS's steps drive expiry.
- The OMS expires an order without cancelling it at the venue. With a real venue, a fill that
  crosses the expiry is refused (the order is no longer LIVE): a position risk to settle before
  connecting one.
- Session-bound times in force (`AT_THE_OPENING`, `AT_THE_CLOSE`, `GOOD_TILL_CROSSING`, IOC, FOK)
  expire at the end-of-day cutoff, not at their session. IOC/FOK remainders are cancelled by the
  venue first.
- No good-till-cancel: an order that should stay working across days needs GOOD_TILL_DATE with an
  `expireTime`.
- A DAY order created in the moment between end of day starting and its query is expired with
  the day.
- The first end of day after deployment closes every finished order ever recorded, one
  transaction each.

## Verification

`OrderStateMachineConfigTest`, `OrderLifecycleCommandProcessorTest`, `CommandListenerTest`,
`OrderExpiryCloseIntegrationTest`, `EndOfDayIntegrationTest`, `EndOfDaySchedulerTest`,
`EndOfDayTimesTest`, `OrderExpiryServiceTest`, `ExpireTimePolicyTest`, `AssignExpireTimeTaskTest`,
`ValidateOrderTaskTest`, `BuildMarketOrderTaskTest`, `OrderExpireTimeIntegrationTest`,
`OrderPlaceIntegrationTest`, `ExchangeEngineTest`; trading calendar (SPEC-0104): `TradingCalendarTest`,
`TradingCalendarConfigTest`, `VenueResolverTest`, `ExpireTimePolicyVenueTest`, `EndOfDayServiceVenueTest`,
`VenueEndOfDaySchedulerTest`, `TradingCalendarMetricsTest`, `ShippedTradingCalendarTest`,
`TradingCalendarIntegrationTest`, `PerVenueEndOfDayIntegrationTest`. Conventions: [Testing Patterns](../delivery/testing.md).
