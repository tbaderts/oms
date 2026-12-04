# Proposal — SPEC-0094: Store order notices in a structured jsonb field

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The OMS has no place on the order for what the OMS itself has to say about it.
- An order's `text` holds the client's or the broker's instruction (FIX Text 58). Since SPEC-0003, no
  lifecycle command writes to it.
- The only system message on the order is `rejectReason`, which holds one string: the latest refusal
  (venue reject, cancel reject, replace reject, or a refusal resolved for a client order's tree).
- Everything else the OMS knows about an order exists only in the `order_events` command payloads or
  in the logs, and never reaches the order, the published `OrderMessage`, the query API or oms-ui.

Evidence: SPEC-0093 (verify, reviewer finding 1) found that an expiry reason such as
"GOOD_TILL_DATE order expired: expire time … reached" is written only to the EXP event's command.
A trader looking at an expired order cannot see why it expired. The requester ruled out putting such
reasons in `text`. They asked instead for a structured, extensible field, holding entries with a
text, a severity and a type, for the errors and warnings the OMS "might have to store with the
order" (ticket Goal).

If nothing is done, each new system message either gets its own column, as `rejectReason` did,
overwrites the client's text, or stays invisible. And `rejectReason` keeps only the latest
refusal: an earlier one is lost from the order as soon as another comes.

Relates to: `domain/model/order.md`, `domain/concepts/order-lifecycle.md`,
`capabilities/functional-requirements/FR-012-expose-reject-reason.md`,
`capabilities/order-expiry-and-close.md`.

## What Changes

- **New field on the order: `notices`.** An ordered list (oldest first) of notices. Each notice has:
  - `type`: a short code saying what it is about, for example `EXPIRY`, `VENUE_REJECT`,
    `CANCEL_REJECT` or `REPLACE_REJECT`. It is a string, so new kinds need no contract change;
  - `severity`: `INFO`, `WARNING` or `ERROR`;
  - `text`: a human-readable message;
  - `time`: when the OMS recorded it.

  It is stored as one `jsonb` column on `orders`. It appears in `OrderMessage` (Avro), the query
  API `Order` schema, the streaming service's order DTO and oms-ui. The field is additive and
  optional; an order without notices has an empty list (null on the wire for old messages).
- **Expiry writes a notice.** When an order is expired (poll or end of day), a notice of type
  `EXPIRY`, severity `INFO`, carrying the same reason text SPEC-0093 put on the EXP command, is
  appended to the order.
- **Refusals also write a notice.** Every write of a refusal to `rejectReason` also appends a notice
  with the same text:
  - `VENUE_REJECT` (`ERROR`) for an order reject;
  - `CANCEL_REJECT` (`WARNING`) for a cancel reject, from the venue or resolved by the OMS for a
    client order;
  - `REPLACE_REJECT` (`WARNING`) for a replace reject, from the venue or resolved by the OMS.

  Unlike `rejectReason`, notices are never cleared by a later request, so the order keeps the whole
  history.
- **`rejectReason` stays as it is.** Same meaning (latest refusal), same clearing rules, same
  consumers. Nothing breaks.
- **oms-ui shows notices.**
  - The order detail panel lists them: time, severity, type and text, with the severity marked.
  - Both blotters offer a "Notices" column showing the latest notice's text.
- **Stale OpenAPI descriptions fixed** (carried over from SPEC-0093, reviewer finding 2):
  - `oms-query-api.yml` `expireTime` no longer mentions the removed `oms.expiry.gtc-max-days`;
  - `oms-cmd-api.yml` `timeInForce` says `GOOD_TILL_CANCEL` is refused.

  These are description-only changes.

No breaking changes: every contract change is an additive optional field or a description.

## Scope

### In scope

- The `notices` column (new Liquibase changeset), the order entity, the oms-core mappers, the order
  event snapshot (follows the entity).
- `Notice` in `OrderMessage.avsc` and in the query API `Order` schema; the OpenAPI description
  fixes above.
- The writers listed in What Changes: expiry, and every path that sets `rejectReason` today
  (`ApplyLifecycleActionTask` for REJECT / CANCEL_REJECT / REPLACE_REJECT and the OMS-resolved
  refusals in `PendingRequestResolver`).
- oms-streaming-service mapping and field metadata; oms-ui types, detail panel and blotter column.
- Tests and knowledge-base updates.

### Out of scope

- **Removing or deprecating `rejectReason`.** It stays; whether to retire it in favour of notices is
  a later decision (see Open Questions).
- **Other writers.** For example, a warning when a market order's expire time is capped at its
  client order's, or the exchange simulator sending warnings. They can be added later without a
  contract change, since `type` is a free code.
- **Filtering or sorting by notices** in the query API search. The field is returned, not
  searchable.
- **Refused commands that never create or change an order** (validation failures returning HTTP
  400). There is no order to attach a notice to.
- **Backfilling notices** from the event history of existing orders. They start with none.
- **Notices on executions.**

## Acceptance Criteria

- **AC-1** — Given a LIVE GOOD_TILL_DATE order whose expire time has passed, when the expiry poll
  expires it, then the persisted order, the query API response for it and the `OrderMessage`
  published for the EXP event each carry exactly one notice. It has type `EXPIRY`, severity `INFO`,
  a text equal to the EXP command's text, and a time. The order's `text` is unchanged.
- **AC-2** — Given a LIVE DAY order, when end of day expires it, then the order has an `EXPIRY` /
  `INFO` notice whose text is the end-of-day expiry reason. Given an order expired the same way
  without a stored expire time, the notice text says so ("… no expire time").
- **AC-3** — Given an UNACK order, when an `OrderRejectCmd` with text "Unknown symbol ZZZZ" is
  applied, then the order has `rejectReason = "Unknown symbol ZZZZ"`, as before, and one notice
  `VENUE_REJECT` / `ERROR` / "Unknown symbol ZZZZ".
- **AC-4** — Given a LIVE order, when a cancel is rejected ("Too late to cancel"), then a new cancel
  request is made and is rejected again ("Still too late"), then `rejectReason` is "Still too late"
  and the order has two `CANCEL_REJECT` / `WARNING` notices in that order, with those texts. The
  cancel request in between cleared `rejectReason` but no notice.
- **AC-5** — Given a client order whose replace is refused by one of its market orders (resolved
  by the OMS), when the refusal is applied, then the client order has a `REPLACE_REJECT` /
  `WARNING` notice with the same text as its `rejectReason`.
- **AC-6** — Given an order without notices, when it is read through the query API or published
  as `OrderMessage`, then `notices` is an empty list. Given the previous `OrderMessage` schema and
  query API, when the new versions are built, then they are backward compatible (additive optional
  field; `OrderMessageCompatibilityTest` passes). `./gradlew check` passes in oms-contracts and
  every consumer.
- **AC-7** — Given a reject text longer than 255 characters, when it is applied, then the notice
  text holds its first 255 characters (as `rejectReason` does) and the reject still succeeds.
- **AC-8** — Given an order with notices, when it reaches oms-ui through the query API or the
  streaming service, then:
  - the order detail panel lists every notice with its time, severity, type and text;
  - the column selector offers a "Notices" column showing the latest notice's text;
  - an order without notices shows none and no error.
- **AC-9** — Given the OpenAPI contracts, when they are read, then the `expireTime` description in
  `oms-query-api.yml` no longer mentions `gtc-max-days`, and the `timeInForce` description in
  `oms-cmd-api.yml` says `GOOD_TILL_CANCEL` is refused.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base. oms-exchange-simulator and oms-price-service only rebuild against the new contracts. |
| Contracts (OpenAPI / Avro) | Additive: an optional `notices` array of `Notice` records (`type`, `severity` enum, `text`, `time`) on `OrderMessage.avsc`, and the same on the query API `Order` schema. Description-only fixes in `oms-query-api.yml` and `oms-cmd-api.yml`. |
| Data (tables, migrations) | A new `orders.notices jsonb` column through a new Liquibase changeset (next number). Existing rows are not backfilled; an empty or null value means no notices. `order_events` snapshots follow the entity. |
| Events / Kafka topics | `OrderMessage` on the orders topic gains the optional field. No new topic. |
| Consumers (oms-ui, downstream) | oms-ui: a detail-panel section and a blotter column. oms-streaming-service: maps the field through and lists it in its field metadata. mission-control reads `OrderMessage` and ignores the new field (Avro reader schema, additive default). |
| Knowledge base | `domain/model/order.md`, `domain/model/domain-model.md`, `domain/concepts/order-lifecycle.md` (expiry and refusals), `capabilities/order-expiry-and-close.md`, FR-012 (relation to notices), the UI order-detail page. |

## Open Questions

- [resolved] Keep `rejectReason`, or move it into notices? → assumption: keep it, with its meaning
  and clearing rules unchanged, and also write each refusal as a notice. Removing it would break
  oms-ui, mission-control and the query API (a public contract change). Retiring it can be a later
  ticket once notices are in use. Please confirm when you approve.
- [resolved] Is `type` an enum or a free string? → assumption: a string code, documented with the
  known values (`EXPIRY`, `VENUE_REJECT`, `CANCEL_REJECT`, `REPLACE_REJECT`). New kinds then need no
  Avro or OpenAPI change, which is the flexibility the Goal asks for. `severity` is a fixed enum
  (`INFO`, `WARNING`, `ERROR`) so the UI can style it.
- [resolved] Does a notice list grow without bound? → assumption: append only, and keep at most the
  latest 50 per order, dropping the oldest. An order sees only a handful of refusals and one expiry,
  so the cap only guards against a runaway writer. Cheap to change.
- [resolved] Which severity for an expiry? → assumption: `INFO`. Expiry is the normal end of a timed
  order, not a failure. A venue reject is `ERROR`; a refused cancel or replace is `WARNING`, because
  the order itself is still working.
- [resolved] Max text length → assumption: 255 characters, the same as `rejectReason` (AC-7).
- [deferred] Should the OMS write notices for its own warnings (for example a market order's expire
  time capped at the client order's) or accept notices from the venue? → safe to defer: the field
  and the `type` code take new writers without a contract change.
