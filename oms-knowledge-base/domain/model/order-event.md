---
aliases: [domain/order-event]
type: Domain Concept
title: "Order Event"
description: "Append-only log entry recording each order state change with a per-order version, the command, the resulting state and a snapshot of the order."
tags: [event-sourcing, audit, entity]
status: draft
updated: "2026-12-25T15:04:00Z"
entity: "OrderEvent"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/model/OrderEvent.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/model/Event.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OrderReplayService.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/003-event-sourcing-and-outbox.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/006-order-event-command-id.yaml"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/EventSourcingIntegrationTest.java"
---
# Order Event

Every change to an order appends one row to `order_events` in the same transaction as the change
itself. The log is the audit trail and the source for replay.

## Structure

| Field | Meaning |
|---|---|
| `orderId`, `version` | The order and a contiguous per-order sequence starting at 1; unique `(order_id, version)` (`uq_order_events_order_id_version`, held on `order_event_keys` since the table is partitioned: SPEC-0052) |
| `event` | What happened: `NEW_ORDER`, `ACK`, `PARTIAL_FILL`, `FILL`, `CXL`, `REJ`, `CXL_REQUEST`, `CXL_REJ`, `EXP`, `CLOSE` (SPEC-0029), the execution lifecycle events `EXEC_BUST`, `EXEC_CORRECT`, `EXEC_WHACK` (SPEC-0044), and on a client order `PLACE`, `CHILD_REJ`, `CHILD_CXL`, `CHILD_EXP` (SPEC-0022); replace `REPLACE_REQUEST`, `REPLACE`, `REPLACE_REJ`, and on a client order `CHILD_CXL_REJ`, `CHILD_REPLACE`, `CHILD_REPLACE_REJ` (SPEC-0023); on a client order `CHILD_EXEC_BUST`, `CHILD_EXEC_CORRECT` (SPEC-0030) |
| `rootOrderId`, `causedByOrderId`, `causedByVersion` | The order's tree, and the event in the tree that caused this one: a market order's answer on its client order (SPEC-0022), or a client order's request on its market orders (SPEC-0023); below |
| `execId` (`exec_id`) | The execution the event is about, when it is about one: a fill, bust, correction or whack (SPEC-0044). Indexed with `order_id` (`idx_order_events_order_id_exec_id`). Older fills were backfilled from the stored command, or by position for fills recorded without one. The query API filters on it: `GET /api/query/orders/{orderId}/events?execId=…` |
| `transaction` | The command that caused it, as received over REST or Kafka (fills included). Null only for events recorded by internal callers that have no command |
| `commandId` (`command_id`) | The command's `commandId`, when it has one: over REST every command but a create must (SPEC-0145), and over Kafka the header carries it. Unique per order (`uq_order_events_order_id_command_id`); it is what [de-duplication](../../capabilities/functional-requirements/FR-010-deduplicate-lifecycle-commands.md) looks up. Null otherwise; rows written before the column existed were backfilled from `transaction` |
| `resultingState`, `orderSnapshot` | The state and the full order after the change |
| `timeStamp` | When it was recorded |
| `correlationId`, `causationId` (`correlation_id`, `causation_id`) | The causing command's ids, from the Kafka header or the REST body (SPEC-0049). A command sent without a correlation id is recorded under the order's root order id, so new events always have one (SPEC-0145); events recorded before that may have none. `correlation_id` is indexed (`idx_order_events_correlation_id`), so every event of one business flow can be found |
| `principal`, `source` | Who sent the causing command and where it entered: `KAFKA` with the header's `producer`, `SCHEDULER` with the job (`oms-core:expiry`, `oms-core:end-of-day`), `REST` with the authenticated caller the bearer token names (`preferred_username`, else `sub`; SPEC-0097). REST events recorded before SPEC-0097 have no principal (SPEC-0049) |
| `changes` | What the event changed, as jsonb `{"<field>": {"from": old, "to": new}}`: the difference between the order as the command loaded it and as it saved it (SPEC-0049). Only changed fields are listed; numbers compare by value. A first event lists every field set at creation with `from` null. A partial fill, for example, lists `cumQty`, `leavesQty` and `txNr`, not `state`, which stays `LIVE` |

The five SPEC-0049 columns are null on events recorded before changelog 016; there is no backfill.
The query API returns them on every entry of `GET /api/query/orders/{orderId}/events`.

**Order trees (SPEC-0022, changelog 023).**
- **`root_order_id`.** Set on every new event: the client order for a market order placed from it,
  the order itself for a root. Indexed with `id` (`idx_order_events_root_order_id`), so a tree's
  history is one query: `where root_order_id = ? order by id`. Null on events recorded before
  changelog 023, where it means the order's own id (every such order is its own root).
- **`caused_by_order_id` and `caused_by_version`.** On a client order's event that one of its market
  orders' events caused, they name that event.
- **New events on a client order:**
  - `PLACE`: a market order placed, `placeQty` up;
  - `CHILD_REJ`, `CHILD_CXL`, `CHILD_EXP`: a market order rejected, cancelled or expired, its open
    quantity returned;
  - `PARTIAL_FILL` and `FILL`: a market order's fill.
  - `CHILD_CXL_REJ`, `CHILD_REPLACE_REJ`: a market order refused a cancel or replace, nothing moves;
  - `CHILD_REPLACE`: a market order replaced, `placeQty` moved by its `orderQty` change (SPEC-0023).
  - `CHILD_EXEC_BUST`, `CHILD_EXEC_CORRECT`: an execution of a market order busted, whacked or corrected;
    `cumQty`, `avgPx` and the state follow, and `placeQty` when the market order is finished (SPEC-0030).
- **Requests downward (SPEC-0023).** A client order's cancel or price replace that fans out appends
  a `CXL_REQUEST` or `REPLACE_REQUEST` on each open market order, caused by the client's request
  event, in the same transaction.
- **Resolution (SPEC-0023).** The market order answer that leaves none pending appends a second
  client event, `CXL`, `CXL_REJ`, `REPLACE` or `REPLACE_REJ`, caused by the same answer. It is
  recorded with `command_id` null (`appendFollowUpEvent`): the command's key is already on the
  client's `CHILD_*` event, and a redelivered answer is refused on the market order's own key.
- **One transaction.** The client order's event is appended in the market order's transaction,
  right after the market order's own. Both carry the causing command; their `(order_id, command_id)`
  keys differ, so a redelivered `OrderPlaceCmd` collides on the client order's and rolls back whole.
- **The API.** All three fields are on `OrderEventDto`.

`OrderEventAppender` is the only writer. It takes the next version from the order itself
(`txNr + 1`, no query), sets it on the order, writes the event and stages an
[outbox message](outbox-message.md) in the caller's transaction (SPEC-0027). The order's `txNr` is
therefore always the version of its latest event. A concurrent writer that took the same version
makes the insert fail on `uq_order_events_order_id_version`, and the appender reports it as a
concurrent modification. Because every event carries a snapshot, `OrderReplayService`
reconstructs the order at any version with a single lookup, with the event's version as `txNr`,
and can check that the log has no gaps. Both the replay and the outbox relay find an event through the
index `idx_order_events_order_id_version` on `(order_id, version)` (changelog 030, SPEC-0142), which
every partition has. It is not unique; `order_event_keys` is what keeps versions unique.

**Completeness (SPEC-0147).** `order_event_keys` also says when a key was recorded: `recorded_at`, set by
the column's default (on the primary; the replica receives the value) to the start of the command's transaction, on the database's clock (changelog 033,
index `idx_order_event_keys_recorded_at`). Keys from before the changelog have none.
- **The check.** Every few minutes the reconciler takes the orders whose keys are newer than its last run,
  and checks in one statement per time slice that `orders.tx_nr` is their highest version and that the
  versions run from 1 without a gap. It reads the keys and `orders`, never the events or their snapshots.
- **What it does not see.** An `orders` row changed without an event has no new key, so it is left to the
  reconciler's sample. So is a row whose version is right but whose other fields are not, and an order
  whose only recent event was deleted, because its key goes with the event.
- **What it costs.** One more index entry per event.
- See [Event Sourcing and Replay](../../capabilities/event-sourcing-and-replay.md).

**Partitions and retention (SPEC-0052).**
- **Partitioning.** `order_events` is partitioned by month on `time_stamp`. Its two uniqueness rules
  sit on `order_event_keys`, which triggers keep equal to the events' keys, so the failures above
  are unchanged.
- **Legacy rows.** Events from before time stamps were always set carry `1970-01-01T00:00Z`, the
  migration's marker for an unknown time, in the default partition.
- **Retention.** An order closed longer than the retention period is archived: its events are
  deleted here after a logical replica is verified to hold them, and remain there.
- See [Retention and Archive](../../architecture/concepts/retention-and-archive.md).

An execution is an entity inside the order, not a stream of its own (SPEC-0044):
- **Creation and reversal.** It is created by a fill event and busted, corrected or whacked by a
  later order event naming it in `exec_id`, through
  `OrderEventAppender.appendExecutionLifecycleEvent`.
- **Ordering.** "Was EX-1 busted before EX-2 filled?" is answered by the versions, because both are
  in the one stream.
- **Executions at a version.** `OrderReplayService.executionsAt(orderId, version)` returns the
  executions in force at any version, from `executions.order_version` and `busted_at_version`.

## Related

- [Event Sourcing and Replay](../../capabilities/event-sourcing-and-replay.md)
- Decision: [Event Sourcing](../../architecture/decisions/ADR-002-event-sourcing.md)
- [Order State](order-state.md)
