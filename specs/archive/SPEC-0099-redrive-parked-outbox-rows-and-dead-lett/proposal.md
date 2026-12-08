# Proposal — SPEC-0099: Redrive parked outbox rows and dead letters

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Since SPEC-0077 the outbox relay **parks** a message it has given up on: the row is dead-lettered to
`<topic>.oms-core.DLT`, gets `parked_at`, is never retried, and holds every later message of its
aggregate (same topic and key) behind it. So one bad row freezes publication of that order's (and its
root order's) events to `orders` / `executions` until someone acts. Likewise a command from Kafka
that exhausts the error policy lands on `commands.oms-core.DLT` and is never applied, so a venue's
fill or acknowledgement can be missing from the order.

Operators can **see** both since SPEC-0075 (the Outbox and Dead letters tabs in oms-ui, the
read-only `/api/query/admin/*` endpoints), but cannot **act**:
- FR-024 and `capabilities/event-publication.md` say a parked row holds its aggregate "until an
  operator replays or removes it" and that "replaying or removing one is still a manual step, left to
  a follow-up ticket". Today that step is a hand-written SQL update (reset `attempts`, `parked_at`,
  `first_failed_at`, `next_attempt_at`), which is error-prone and leaves no trace of who did it.
- `ui/admin-ui.md` §9: "Both are read-only: replaying stuck messages and resending dead letters are a
  follow-up ticket."
- There is no supported way at all to put a dead-lettered command back on `commands`.

The review of 2026-12-04 lists this as finding C-1 (ticket 5). Doing nothing means every transient
outage that outlasts the retry window (`kafka.error-policy.retry-for`, default 2 minutes) leaves
orders whose downstream state is frozen, released only by database surgery in production.

## What Changes

- **New admin action: redrive a parked outbox message.** An operator asks oms-core to retry one
  parked row. The row is un-parked (its retry state reset) and the relay publishes it, then the rows
  held behind it, in their normal order, under the normal error policy (if the cause persists it is
  dead-lettered and parked again).
- **New admin action: redrive a dead-lettered command.** An operator asks oms-core to put one record
  of `commands.oms-core.DLT` back on its original topic (`commands`), with its original key and value.
  oms-core then consumes it like any command: applied, refused (e.g. a duplicate under FR-010) or
  failed, and recorded in the command log.
- Both actions are new **mutating** endpoints in the OpenAPI contract (additive; no existing
  operation changes). They are available only in the command service, never in the read-only
  `query` profile (SPEC-0021).
- Every redrive is **audited**: a structured log line naming the authenticated principal (from
  SPEC-0097) and the target, and a counter `oms.admin.redrive{kind,outcome}`.
- **oms-ui**: the Outbox tab's detail of a stuck message gets a **Redrive** button; the Dead letters
  tab's detail of a `commands.oms-core.DLT` record gets a **Redrive** button. Each asks for
  confirmation, shows the result, and refreshes the view. Records of other dead-letter topics show no
  button.
- Knowledge base: the "manual step / follow-up ticket" wording is replaced by the redrive procedure.

No breaking changes.

## Scope

### In scope

- Redrive of a single parked outbox row by id (any aggregate type: `ORDER`, `EXECUTION`,
  `PROJECTION`, `ORDER_EXECUTION`), including rows parked by changelog 020's backfill (no dead letter).
- Redrive of a single record of the command consumer's dead-letter topic `commands.oms-core.DLT`,
  identified by partition and offset, back to the topic named in its `kafka_dlt-original-topic`
  header.
- Error answers as problem details: unknown row or record (404), row not parked or record not
  redrivable (409 / 422, exact mapping in the design), Kafka unreachable (503).
- Audit log line and redrive metric; the two oms-ui buttons with confirmation; KB updates.

### Out of scope

- **Deleting / discarding** a parked outbox row or a dead letter (see Open Questions; if wanted it is
  a separate decision, because it drops an event downstream consumers would never see).
- **Bulk redrive** (all parked rows of a topic, all dead letters of a topic). One target per call.
- Redriving dead letters of **other** topics or services: the outbox's own `<topic>.oms-core.DLT`
  records (the parked row is the thing to redrive, not its dead-letter copy), and dead-letter topics
  of oms-streaming-service, oms-exchange-simulator or oms-price-service.
- Editing a payload before redrive.
- Remembering which dead letters were already redriven (Kafka topics are append-only; the record
  stays on the DLT). Duplicate redrives are made safe by the command path's own idempotency instead.
- **Role-based restriction** of the new endpoints to operators — SPEC-0098 ("restrict
  actuator/admin endpoints") owns that and must include these endpoints. This ticket only requires an
  authenticated caller (SPEC-0097).
- **Alerting** on stuck outbox or dead letters — SPEC-0100.
- Moving the Kafka error policy or dead-letter header handling into a library — SPEC-0107 (assumed
  done before this ticket; the redrive uses whatever module the policy then lives in).
- The oms-ui build migration to Vite — SPEC-0110 (runs in parallel; see Impact).

## Acceptance Criteria

- **AC-1** — Given an order whose `ORDER` outbox row is parked (dead-lettered) and a later row of the
  same aggregate is held behind it, when an authenticated operator redrives the parked row by id, then
  the call answers 2xx, and within 10 s both messages are published on the order topic in
  aggregate-version order and neither row is any longer listed by `GET /api/query/admin/outbox/messages`
  (outbox summary: stuck 0, held 0 for that aggregate).
- **AC-2** — Given an outbox row that is pending (not parked), or an outbox id that does not exist,
  when an operator redrives it, then the call answers 409 (not parked) or 404 (unknown) as problem
  details, and the row's `attempts`, `parked_at`, `first_failed_at` and `next_attempt_at` are
  unchanged.
- **AC-3** — Given a parked row whose cause persists (its payload still cannot be serialized), when it
  is redriven, then it is dead-lettered and parked again under the normal error policy (a new record
  on `<topic>.oms-core.DLT`, `parked_at` set again) and its held rows stay held; nothing is published
  out of order.
- **AC-4** — Given an `ExecutionCreateCmd` for a live order that was dead-lettered to
  `commands.oms-core.DLT`, when an operator redrives that record by partition and offset, then the
  call answers 2xx with the topic, partition and offset it was written to on `commands`, and the
  order's event log gains the fill (one new `order_events` row) with a command-log entry `APPLIED`.
- **AC-5** — Given the dead-lettered command of AC-4 has already been redriven and applied, when the
  operator redrives the same record again, then the order's event log is unchanged (no second fill)
  and the command log records the second delivery as `REFUSED` (duplicate).
- **AC-6** — Given a command-redrive request, when it names a dead-letter topic other than
  `commands.oms-core.DLT`, or a record lacking the `kafka_dlt-original-topic` header, then it answers
  422; when it names a partition/offset holding no record, then 404; when Kafka is unreachable, then
  503 — and in every case nothing is written to any topic.
- **AC-7** — Given oms-core with SPEC-0097 authentication, when any redrive call is made (outbox or
  command, success or refusal), then oms-core emits one
  log line containing the authenticated principal, the kind (`OUTBOX` / `COMMAND`), the target id
  (outbox id, or DLT topic/partition/offset) and the outcome, and increments
  `oms_admin_redrive_total{kind,outcome}` by one; an unauthenticated call answers 401 and changes
  nothing.
- **AC-8** — Given the oms-core `query` profile (read-only query service), when either redrive
  endpoint is called, then it answers 404 (the endpoints do not exist there).
- **AC-9** — Given the oms-ui Outbox tab showing a stuck message, when the operator opens its detail,
  clicks **Redrive** and confirms, then the UI calls the outbox redrive endpoint once and refreshes
  the summary and table; on an error answer it shows the problem detail's title and leaves the view
  as it was. Given the Dead letters tab, the **Redrive** button appears only on records of
  `commands.oms-core.DLT` and, when confirmed, calls the command redrive endpoint with that record's
  partition and offset (component tests).

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-ui |
| Contracts (OpenAPI / Avro) | Additive: two new mutating operations (outbox redrive, dead-letter command redrive) with a result DTO, under tag Admin. Placement (command API vs. a new path in the admin section) decided in design; no Avro change |
| Data (tables, migrations) | None expected: redrive resets existing outbox columns (`attempts`, `first_failed_at`, `next_attempt_at`, `parked_at`; `dead_letter_topic` per design). No new table (no redrive history store) |
| Events / Kafka topics | Redriven commands are produced to `commands` (the original topic) with their original key and value. Outbox redrive publishes to the row's own topic via `OutboxRelay` as usual (P: no direct publishing from the command path — the relay still does it) |
| Consumers (oms-ui, downstream) | oms-ui gains two buttons. Downstream consumers of `orders` / `executions` receive events that were previously held, in order; consumers must already tolerate late delivery. oms-core's command consumer may see a command twice (AC-5), which FR-010 dedup already covers for lifecycle commands and fills |
| Knowledge base | `capabilities/event-publication.md`, `capabilities/functional-requirements/FR-024-retry-failed-publication.md`, `capabilities/non-functional-requirements/NFR-005-dead-letter-failed-commands.md`, `domain/model/outbox-message.md`, `domain/interfaces/query-api.md` and/or `command-api.md`, `architecture/patterns/kafka-messaging.md`, `ui/admin-ui.md` §9 |

## Open Questions

- [deferred] (decide at approval) Should the operator also be able to **discard** a parked outbox
  row (delete it, releasing the rows held behind it) and/or a dead letter? A row whose cause is
  permanent (e.g. a serialization failure) can otherwise never be released: redrive just parks it
  again (AC-3). Discarding means downstream consumers never receive that event version, which changes
  delivery guarantees. → Safe to defer: this ticket adds no discard (non-goal), so no delivery
  guarantee changes; the approver decides whether a follow-up ticket is wanted.
- [resolved] (confirm at approval) May **any authenticated user**, not only an operator role, call
  the redrive endpoints between this ticket and SPEC-0098? → assumption: yes, briefly. SPEC-0098 is
  planned directly after SPEC-0099 and must put these endpoints behind the operator role; nothing is
  released between the two. If the approver disagrees, this ticket gates them behind a single
  operator authority and SPEC-0098 generalises it.
- [resolved] Which dead letters are redrivable? → assumption: only `commands.oms-core.DLT` (the
  command consumer's). The outbox's own `<topic>.oms-core.DLT` records are copies of parked rows; the
  row is redriven instead. Other services' DLTs are out of scope.
- [resolved] Where does a redriven command go? → assumption: the topic in its
  `kafka_dlt-original-topic` header, with the original key, value and non-DLT headers, plus a header
  marking it as a redrive of `<dlt topic>/<partition>/<offset>`; it is processed by the normal command
  consumer, not applied in-process.
- [resolved] How are duplicate redrives of one dead letter handled? → assumption: no redrive history
  is stored; lifecycle commands and fills are deduplicated by commandId (FR-010) and creates by
  `(sessionId, clOrdId)`, so a repeated redrive is refused downstream (AC-5).
- [resolved] What exactly does an outbox redrive reset? → assumption: `attempts` to 0 and
  `parked_at`, `first_failed_at`, `next_attempt_at` to null — the same reset `event-publication.md`
  documents for the manual procedure; whether `dead_letter_topic` is kept as history is a design
  detail.
- [resolved] Single or bulk redrive? → assumption: single target per call; bulk is a follow-up if
  operations need it.
- [resolved] Dependencies on earlier tickets in the planned order → assumption: SPEC-0097 (principal
  available for the audit line, 401 on unauthenticated calls) and SPEC-0107 (error policy in a shared
  module) are done before this ticket starts implementation. If SPEC-0097 is not done, AC-7's
  principal and 401 parts are dropped and the audit line records "anonymous".
