# Proposal — SPEC-0093: Fix order expiry code-review findings

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

SPEC-0089, committed in 1368243, gave every order an `expireTime` from its time in force and drove
all expiry from it. A code review of that change found nine problems (ticket Goal, numbered F1–F9
below). Traders and operations are affected, because orders expire too late, never or too early,
and the expiry text no longer explains itself.

- **F1 — orders that never expire.** The expiry query is `expire_time <= :now`, which a null never
  matches. An open order stored before SPEC-0089 still has a null `expire_time`, and it expires only
  if the start-up `ExpireTimeBackfill` succeeded. The backfill swallows its own failure and is off
  with `oms.expiry.backfill-enabled=false`.
- **F2 — the backfill can be undone.** A command that loaded the order before the backfill saves
  every column and writes the null back.
- **F3 — end of day can miss the day's DAY orders.** `EndOfDayScheduler` passes `clock.instant()`
  as the cutoff. When the cron fires a few milliseconds before 17:00:00, every DAY order whose
  `expire_time` is exactly 17:00:00 is after the cutoff and stays open overnight.
- **F4 — changeset 025 drops `orders.tif_timestamp`** in the same release that removes the field
  from the entity, so an instance on the previous build breaks during a rolling deploy.
- **F5 — GOOD_TILL_CANCEL needs a business decision.**
  - The backfill measures GTC from the received time, so every legacy GTC order older than
    `oms.expiry.gtc-max-days` (365) expires at once after the deploy.
  - The requester's decision: GTC goes away. DAY and GOOD_TILL_DATE are what is used. A GTC order
    still open is expired.
- **F6 — backfill cost.** The backfill scans closed and historical rows too. It issues one
  autocommit `UPDATE` per row, on the start-up thread.
- **F7 — a market order can outlive its client order.** A market order placed with its own time in
  force (`OrderPlaceCmd.timeInForce`) gets that rule's expire time, which may be later than its
  client order's (SPEC-0089 D6). A market order placed as GOOD_TILL_DATE takes the client order's
  expire time without the GTD check that every other GTD order gets.
- **F8 — inconsistent clocks.** `ValidateOrderTask` checks that a GTD expire time is in the future
  against the processing time (`clock.instant()`). `AssignExpireTimeTask` derives every other expire
  time from the received time.
- **F9 — the expiry reason no longer says why.** Every expiry now reads "Expire time reached" or
  "Expired at end of day". It used to say "GTD expiry time reached" or "DAY order expired at end of
  day". The order's `text` is what the blotter and downstream systems show.

**Requester decisions** (2026-12-03, recorded in the ticket log):
- Backward compatibility of `tif_timestamp` (F4) is not a concern.
- Orders stored before SPEC-0089 need no special care.
- GOOD_TILL_CANCEL goes away, inside this ticket. New GTC orders are refused, the enum value stays
  in the contracts, oms-ui stops offering it, and open GTC orders are expired at once.

## What Changes

- **No start-up backfill (F1, F2, F6).**
  - `ExpireTimeBackfill` and `oms.expiry.backfill-enabled` are removed. Nothing writes `expire_time`
    outside order creation.
  - The expiry poll and end of day treat an open order without an `expire_time` as due. Such an
    order can only have been stored before SPEC-0089, and it is expired at the next pass. That fixes
    F1, and with no backfill there is no race (F2) and no start-up cost (F6).
- **End of day uses its scheduled cutoff (F3).** The cutoff is the configured end-of-day instant
  nearest to the moment it fires: `oms.end-of-day.time` in `oms.end-of-day.zone`. This applies to
  the expiry query, the close query and the command ids.
- **GOOD_TILL_CANCEL is withdrawn (F5).**
  - A new order, or a market order placement, with time in force GOOD_TILL_CANCEL is refused with
    "GOOD_TILL_CANCEL is not supported: use GOOD_TILL_DATE with an expireTime".
  - Every open GTC order is due at once: the next poll expires it, whatever its `expire_time`.
  - `oms.expiry.gtc-max-days` and the GTC rule are removed. A legacy GOOD_TILL_DATE order without a
    client expiry no longer falls back to it; it has a null `expire_time` and is due as above.
  - The `TimeInForce` enum value stays in the OpenAPI and Avro contracts, so stored events and
    messages that name it still read.
  - The oms-ui order ticket offers GOOD_TILL_DATE instead of GOOD_TILL_CANCEL, and requires an
    expire time when GOOD_TILL_DATE is chosen.
- **A market order expires no later than its client order (F7).**
  - Its expire time is the earlier of its own time in force's and the client order's.
  - A GOOD_TILL_DATE market order takes the client order's expire time.
  - A placement whose resulting expire time is missing, or not after the received time, is refused
    with a message naming `expireTime`.
- **One instant for GTD validation (F8).** "In the future" means after the command's received time,
  or the clock when that is unknown: the same instant the expire time is derived from.
- **The expiry text says why (F9).**
  - Poll, expire time passed: `"<TIF> order expired: expire time <ISO-8601 instant> reached"`.
  - Poll, GTC: `"GOOD_TILL_CANCEL order expired: time in force no longer supported"`.
  - Poll, no expire time: `"<TIF> order expired: no expire time"`.
  - End of day: `"<TIF> order expired at end of day"`.
  - `<TIF>` is the order's time in force, or `DAY` when it has none (the FIX default).
- **F4 is not changed.** Changeset 025 stays as committed, by the requester's decision.
- **Behaviour, BREAKING for senders of GOOD_TILL_CANCEL:** oms-ui (changed here), and any FIX or
  API client that sends GTC, which now gets a rejection. No OpenAPI or Avro schema changes.

## Scope

### In scope

- oms-core: `OrderExpiryService`, `EndOfDayService`, `EndOfDayScheduler`, `ExpireTimePolicy`,
  removal of `ExpireTimeBackfill`, `ValidateOrderTask`, `BuildMarketOrderTask` and the placement
  validation, `OrderRepository` queries, configuration, and tests.
- oms-ui: the order ticket's time-in-force list and its GTD validation.
- Knowledge base: `capabilities/order-expiry-and-close.md` and the other pages SPEC-0089 changed
  that describe the backfill, GTC or market-order expiry.

### Out of scope

- `tif_timestamp` and changeset 025 (F4: requester decision, no change).
- Removing GOOD_TILL_CANCEL from the OpenAPI or Avro enums. That would break the schema; the value
  stays and is refused.
- Cascading a client order's expiry to its open market orders (still a SPEC-0089 follow-up). F7 only
  caps the child's own expire time.
- A trading calendar.

## Acceptance Criteria

- **AC-1** (F1) — Given a LIVE DAY order whose `expire_time` is null, when the expiry poll runs,
  then the order is expired: state EXP, an `EXP` event, and the text
  `"DAY order expired: no expire time"`.
- **AC-2** (F2, F6) — Given oms-core starts on a database holding orders with a null
  `expire_time`, when start-up completes, then no `ApplicationRunner` has written `expire_time`:
  every such row is unchanged, open or closed. The application context holds no
  `ExpireTimeBackfill` bean.
- **AC-3** (F3) — Given end of day configured for 17:00 New York and a LIVE DAY order whose
  `expire_time` is 17:00:00 today, when end of day fires at 16:59:59.990 New York time, then that
  order is expired. Its expire and close command ids carry today's date, and the run's cutoff is
  17:00:00.
- **AC-4** (F5) — Given a new order with time in force GOOD_TILL_CANCEL, when it is created, then it
  is rejected with "GOOD_TILL_CANCEL is not supported: use GOOD_TILL_DATE with an expireTime" and no
  order is stored. Given a placement from a LIVE client order with `timeInForce` GOOD_TILL_CANCEL,
  then the placement is refused with the same message and no market order is created.
- **AC-5** (F5) — Given a LIVE GOOD_TILL_CANCEL order whose `expire_time` is a year ahead, when the
  expiry poll runs, then it is expired with the text
  `"GOOD_TILL_CANCEL order expired: time in force no longer supported"`.
- **AC-6** (F5, oms-ui) — Given the order ticket, when the time-in-force list is shown, then it
  offers GOOD_TILL_DATE and not GOOD_TILL_CANCEL. When GOOD_TILL_DATE is chosen without an expire
  time, the ticket shows the error "Expire time is required for Good till date" and does not submit.
- **AC-7** (F7) — Given a LIVE client order with `expire_time` T:
  - when a market order is placed with a time in force whose rule gives a time later than T, then
    the market order's `expire_time` is T;
  - when the rule gives a time earlier than T, then it is that earlier time;
  - when it is placed as GOOD_TILL_DATE, then its `expire_time` is T;
  - when T is at or before the placement's received time, then the placement is refused, no market
    order is created, and the message names `expireTime`.
- **AC-8** (F8) — Given a new GOOD_TILL_DATE order whose `expireTime` is after the command's
  received time but before its processing time, when it is processed, then it is accepted with that
  `expire_time`. Given one whose `expireTime` is at or before the received time, then it is
  rejected with "expireTime must be in the future for GOOD_TILL_DATE orders".
- **AC-9** (F9) — Given a LIVE GOOD_TILL_DATE order past its expire time E, when the poll expires
  it, then the order's `text` and its `EXP` event read
  `"GOOD_TILL_DATE order expired: expire time <E as ISO-8601> reached"`. Given an open DAY order, or
  one without a time in force, expired by end of day, then the text reads
  `"DAY order expired at end of day"`.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none. GOOD_TILL_CANCEL stays in the enums; only its acceptance changes |
| Data (tables, migrations) | none. No changeset; the backfill that wrote `expire_time` at start-up is removed |
| Events / Kafka topics | `EXP` events and published orders carry the new `text`; no schema change |
| Consumers (oms-ui, downstream) | **BREAKING behaviour for GTC senders**: GOOD_TILL_CANCEL orders and placements are rejected. oms-ui offers GTD instead. Open GTC orders expire at the next poll. A market order is capped at its client order's expire time |
| Knowledge base | `capabilities/order-expiry-and-close.md`, `domain/model/order.md`, `domain/concepts/order-lifecycle.md`, `ui/order-entry.md`, `delivery/testing.md` where they describe the backfill, GTC or market-order expiry |

## Open Questions

- [resolved] F5, legacy GTC orders → requester: GOOD_TILL_CANCEL goes away. New ones are refused,
  the enum value stays in the contracts, oms-ui drops it, open ones expire at once. Done in this
  ticket.
- [resolved] F4, `tif_timestamp` deploy order → requester: not a concern; changeset 025 stays.
- [resolved] Fix F1/F2/F6 by moving the fill-in into the expiry pass, or by removing it? →
  Requester: orders stored before SPEC-0089 need no special care. Assumption: removing the backfill
  and treating a null `expire_time` on an open order as due is the simplest fix. Such an order
  expires at the next poll instead of at its computed time. Objection welcome at proposal review.
- [resolved] F8: which instant should both sides use, received or processing? → assumption: the
  received time, the boundary instant the OMS takes responsibility at. Expire times are already
  derived from it. An order accepted this way but already due is expired by the next poll.
- [resolved] F7 reverses SPEC-0089 decision D6 (no cap). → The ticket Goal asks for it; the cap is
  min(own rule, client's).
- [deferred] Cascading a client order's expiry to its open market orders → safe to defer: with the
  F7 cap, a market order's own expire time is never later than its client order's, so the poll
  expires both by then.
