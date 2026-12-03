# Proposal — SPEC-0089: Derive expire time for every order from TIF

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The order model carries two timestamps for time in force, `expireTime` (FIX 126) and
`tifTimestamp`, and only one of them is used:

- **`tifTimestamp` is dead.** Nothing sets it: `OrderMapper` ignores it on create, so the
  `tif_timestamp` column, the query API's `OrderDto.tifTimestamp`, `OrderMessage.tifTimestamp` and
  oms-ui's "TIF Timestamp" detail field are always null.
- **`expireTime` is set only when the client sends one**, which in practice means GTD orders.
  Whether an order may be expired is worked out from `timeInForce` in several places:
  - `OrderRepository.findIdsToExpire` handles GTD by `expireTime`.
  - `findDayOrderIds` handles DAY and null TIF by type, at end of day.
  - GTC is never expired.
  - AT_THE_OPENING, AT_THE_CLOSE and GOOD_TILL_CROSSING are never expired either; this is a known
    gap in [Order Expiry and Close](../../../oms-knowledge-base/capabilities/order-expiry-and-close.md).
  - A GTD order without `expireTime` silently behaves as GTC; another known gap.

The requester wants a single timestamp on every order that says when the order may be expired
and/or closed, derived from its time in force, and wants the redundant one gone (ticket Goal).
Without the change, expiry rules stay spread across TIF-specific queries. Operations and downstream
consumers can't see from the order when it will leave the market. A dead field also stays in three
contracts and the UI.

## What Changes

- **Every new order gets an `expireTime`**, client and market orders alike, computed at creation
  from its time in force:
  - **DAY** (or no TIF, the FIX default) and the session-bound TIFs (**IMMEDIATE_OR_CANCEL**,
    **FILL_OR_KILL**, **AT_THE_OPENING**, **AT_THE_CLOSE**, **GOOD_TILL_CROSSING**): the next end of
    day (`oms.end-of-day.time` in `oms.end-of-day.zone`) at or after the order is received.
  - **GOOD_TILL_DATE**: the client's `expireTime`. A GTD order without one, or with one that is not
    in the future, is **rejected**. Today it is accepted and never expires.
  - **GOOD_TILL_CANCEL**: received time plus a configurable maximum lifetime,
    `oms.expiry.gtc-max-days` (default 365), cut to that day's end-of-day cutoff.
  - A client-sent `expireTime` on a non-GTD order is ignored and replaced by the computed one.
- **Expiry is driven by `expireTime` alone.** The scheduled expiry step expires every LIVE or
  UNACK order whose `expireTime` has passed, whatever its TIF, and end of day keeps closing finished
  orders as today. This change has two visible effects. First, GTC orders now expire at their
  maximum lifetime. Second, the session-bound TIFs above now expire at end of day.
- **Existing open orders** that have no `expireTime` get one, computed by the same rule from the
  time they were received, so none is left that can never expire.
- **`tifTimestamp` is removed** from the `Order` entity, the `orders` table (new Liquibase
  changelog; the column is always null, so no data is lost) and oms-ui.
- **BREAKING** (query API): `OrderDto.tifTimestamp` is removed from `oms-query-api.yml`. Two
  consumers rely on it:
  - oms-ui, whose detail panel is updated in this ticket;
  - any external caller reading the field, which always got null.
- **Avro `OrderMessage.tifTimestamp` stays**, marked deprecated and always null, because P-04
  forbids removing Avro fields. `OrderMessage.expireTime` is now always populated.
- `oms-cmd-api.yml`: the description of `expireTime` states it is required for GTD, ignored for
  other TIFs, and computed by the OMS. The field's shape does not change.

## Scope

### In scope

- The expire-time rule per TIF, applied on order create (REST and Kafka) and when a market order
  is placed.
- Rejecting GTD orders that have no `expireTime`, or one in the past.
- Expiry by `expireTime` for every TIF, which replaces the TIF-based DAY and GTD queries.
- A backfill of `expireTime` for existing open orders.
- Removing `tifTimestamp` from the entity, the table, the query API and oms-ui, and deprecating it
  in Avro.
- Knowledge-base updates: order, domain model, order expiry and close, and order lifecycle.

### Out of scope

- A trading or holiday calendar, and per-venue sessions. End of day stays one daily cutoff.
- Changing `expireTime` through replace (`OrderReplaceRequestCmd`). Replace still changes only
  quantity and price.
- Cancelling at the venue on expiry. This is an existing gap and is unchanged.
- Changing when finished orders are closed: they still close at the next end of day.
- FIX `ExpireDate` (432) and expire-time precision handling.
- Removing the Avro `tifTimestamp` field: that needs a new schema version, a later ticket.

## Acceptance Criteria

- **AC-1** — Given end of day 17:00 America/New_York, when a DAY order (or one with no time in force) is created at 10:00 New York time, then the persisted order, its query API representation and its published `OrderMessage` carry `expireTime` = 17:00 New York time the same day; and when it is created at 17:30, then `expireTime` is 17:00 the next day.
- **AC-2** — Given end of day 17:00 America/New_York, when an order with time in force IMMEDIATE_OR_CANCEL, FILL_OR_KILL, AT_THE_OPENING, AT_THE_CLOSE or GOOD_TILL_CROSSING is created at 10:00 New York time, then its `expireTime` is 17:00 New York time the same day.
- **AC-3** — Given `oms.expiry.gtc-max-days` = 365, when a GOOD_TILL_CANCEL order is created on day D, then its `expireTime` is the end-of-day cutoff of day D + 365.
- **AC-4** — Given a GOOD_TILL_DATE order create with a future `expireTime` T, when it is created, then the order's `expireTime` is T; and given a non-GTD order create that carries an `expireTime`, then the order's `expireTime` is the computed one, not the client's.
- **AC-5** — Given a GOOD_TILL_DATE order create with no `expireTime`, or with one at or before the current time, when it is submitted over REST, then the response is 400 with a validation error naming `expireTime` and no order or event is persisted; and when it is submitted over Kafka, then no order is persisted.
- **AC-6** — Given a client order with time in force GTC, when a market order is placed for it with time in force DAY, then the market order's `expireTime` is the DAY rule's value; and when it is placed without its own time in force, then it carries the client order's `expireTime`.
- **AC-7** — Given LIVE or UNACK orders of any time in force, including GTC and AT_THE_CLOSE, when the scheduled expiry runs at a time after their `expireTime`, then each is moved to EXP with an `EXP` event and a published `OrderMessage`. Orders whose `expireTime` is still in the future are left unchanged, and so are orders already finished. A second run on the same day does not create a second `EXP` event for any order.
- **AC-8** — Given an open order persisted before this change with a null `expireTime`, when the migration and backfill have run, then no LIVE or UNACK order has a null `expireTime`, and each backfilled value follows the rule of AC-1 to AC-3 applied to the order's received time.
- **AC-9** — Given the new schema, when an order is queried through the query API, then the response has no `tifTimestamp` field. The `orders` table has no `tif_timestamp` column, Liquibase validates, and the published `OrderMessage` still deserialises against the previous registered schema version (the Avro compatibility tests pass).
- **AC-10** — Given oms-ui's order detail panel, when an order is shown, then it shows Expire Time and no TIF Timestamp field.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-ui, oms-knowledge-base (verify also runs the modules that oms-contracts impacts) |
| Contracts (OpenAPI / Avro) | `oms-query-api.yml`: `tifTimestamp` removed (**BREAKING**). `oms-cmd-api.yml`: `expireTime` description only. `OrderMessage.avsc`: `tifTimestamp` doc marked deprecated (compatible); no field removed |
| Data (tables, migrations) | New changelog `025-…`: drop `orders.tif_timestamp` (always null) and backfill `expire_time` for open orders; maybe an index on `(state, expire_time)` |
| Events / Kafka topics | `OrderMessage.expireTime` always set; `tifTimestamp` always null (as today). New EXP events for GTC and session TIFs when they expire. No new topics |
| Consumers (oms-ui, downstream) | oms-ui: detail panel drops TIF Timestamp. oms-streaming-service: reads `expireTime` through its existing mapping, no change expected. Exchange simulator: none |
| Knowledge base | `domain/model/order.md`, `domain/model/domain-model.md`, `capabilities/order-expiry-and-close.md` (and the known-gaps list), `domain/concepts/order-lifecycle.md` |

## Open Questions

- [resolved] Which of the two timestamps to keep? → `expireTime`: it is FIX 126, already used for GTD, exposed in all three contracts and query-filterable. `tifTimestamp` is never written.
- [resolved] What `expireTime` does a GTC order get, given the goal says all orders have one? → assumption: received time + `oms.expiry.gtc-max-days` (default 365) at the end-of-day cutoff, so GTC orders now expire. **Semantic change, please confirm the default** (common broker caps are 90–365 days), or say that GTC should stay without an expiry.
- [resolved] Should a GTD order without `expireTime`, or with one in the past, be rejected? → assumption: yes (400 / not persisted); today it silently never expires. **Behaviour change for clients, please confirm.**
- [resolved] Should "safe to be closed" change when finished orders close? → assumption: no. A finished order still closes at the next end of day (waiting until a GTC order's `expireTime` would keep filled orders open for months). `expireTime` governs expiry of open orders only. Reopen if closing should wait for `expireTime`.
- [resolved] Remove `tifTimestamp` from the query API (BREAKING) or only deprecate it? → assumption: remove it. It has always been null, and oms-ui, the only known consumer, is updated here. The Avro field is only deprecated, because P-04 forbids removals.
- [resolved] Should IOC/FOK and the session-bound TIFs get an end-of-day `expireTime`? → assumption: yes. None of them can outlive the trading day, and the end-of-day cutoff is the only session boundary the OMS knows.
