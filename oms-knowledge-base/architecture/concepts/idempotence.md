---
type: Architecture
title: "Idempotence"
description: "How the OMS makes sure that a command, fill or message that arrives twice takes effect once: the identity and unique key at each layer, what the sender of a duplicate is told, and what a Kafka consumer must do."
tags: [idempotence, duplicate, retry, at-least-once, command-id, deduplication]
status: stable
updated: "2027-01-02T08:23:28Z"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:46:49Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandContent.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/017-partition-order-events.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DuplicateCommandIntegrationTest.java"
relations:
  specifies: [/capabilities/execution-processing.md]
  decidedBy: [ADR-005]
---
# Idempotence

**A repeat is refused, not replayed.** Kafka delivers at least once, clients resend when they get no
answer, and operators redrive dead letters. So the same command or message can arrive more than
once anywhere. Each receiver makes it take effect once: nothing changes the second time, and the
sender is told that it was a repeat. A message that reuses an id with other content is no repeat: it is
refused as a [conflict](#same-id-other-content).

In oms-core every guarantee is a unique key, written in the same transaction as the effect
([Transactions and Locking](../patterns/transaction-handling.md)). The lookup before it only gives a
cheaper and clearer answer. If two copies race past the lookup, the unique key stops the second.

## Identities and keys by layer

This table lists what identifies a repeat at each layer.

| Layer | Identity | Lookup | Guaranteed by |
|---|---|---|---|
| Create | `(sessionId, clOrdId)` | `PersistOrderTask` | `uq_orders_session_cl_ord_id` |
| Create that brings its own `orderId` | `orderId` | `PersistOrderTask`, with `UsedOrderIds` | `uq_orders_order_id`; for archived orders the key of `archived_order_ids` |
| Every other command | `(orderId, commandId)` | `DeduplicateCommandTask` | `uq_order_events_order_id_command_id`, on `order_event_keys` |
| Fill, in addition | `(orderId, execId)` | `DeduplicateExecutionTask` | `uq_executions_order_id_execid` |
| Outbox to Kafka | none | the row is deleted after the broker's acknowledgement | nothing: a crash in between publishes the message again |
| Kafka producer | the client's sequence numbers | the broker | `enable.idempotence`; covers the client's own resends only |
| Streaming service | `(orderId, version)` | `LateVersionFilter`, in memory | nothing after a restart; each subscription's snapshot judges the message then |

An `orderId` is used once, whatever else the create says. Its check comes after the one on the `clOrdId`, so an
order resent unchanged is told that its `clOrdId` is a duplicate.

The unique key `(order_id, version)` on the event log is not a duplicate check. It catches a lost
race between two different commands, which is
[retried](../patterns/transaction-handling.md#what-is-retried).

## The command id

`commandId` names one command on one order.

- **Required** over REST for every type but a create (`CommandIdRequiredValidator`); without it the
  answer is 400 `validation-failed`. Over Kafka it is a required field of the `CommandHeader`.
- **Stored** with the event that the command appended, in `order_events.command_id`. One event has none:
  the one that completes a client order's pending cancel or replace after an event of a market order
  (`OrderEventAppender.appendFollowUpEvent`).
- **A create** may carry one, and it is stored, but a create is recognised by its `clOrdId`.
- **Never use an id twice in an order tree.** The key is per order, so another order accepts the same
  id. But a command that also changes a related order stores its id on that order's event too: a
  fill of a market order adds an event to the client order. If the client order already has the id,
  the whole command is refused as a [conflict](#same-id-other-content).
- **A failed or refused attempt leaves no id behind.** It has only its `command_log` row, and
  `command_log.command_id` is not unique: there is one row per attempt. The same id can be sent again.

## Where duplicates are checked in a pipeline

The check runs after the [tree lock](../patterns/transaction-handling.md#order-in-which-rows-are-locked) and before
the check of `expectedOrderVersion`. So a resent command is told "duplicate" and not "wrong version", and
two copies cannot both pass the lookup of the same order.

- **A fill is recognised in any order state**, because `DeduplicateExecutionTask` runs before the
  validation. A repeat of the last fill does not fail on a filled order.
- **A resent create skips the pre-trade limits** (`OrderRules`), so it is told that it is a duplicate
  and not that a limit is reached. The other order rules still run before the duplicate check: a resent GTD
  order whose `expireTime` has passed, or whose instrument or account is no longer active, is refused for
  that reason, although the first one was applied.
- **Held orders come first.** While an order tree is
  [held behind a dead letter](../patterns/kafka-messaging.md#held-behind-a-dead-letter), a repeat is
  answered as held and not as a duplicate.

`expectedOrderVersion` is a precondition and not idempotence: it protects a client from acting on an old
state ([optimistic check](../patterns/transaction-handling.md#optimistic-check)).

## When the same command arrives twice

| Command | REST | Kafka |
|---|---|---|
| Create | 400 with a `CommandResult` of status `FAILED`: "Duplicate order for sessionId=… and clOrdId=…" | acknowledged |
| Create with a used `orderId` | 400 with a `CommandResult` of status `FAILED`: "orderId … is already used by another order" | acknowledged |
| Every other command | 409 `urn:oms:error:duplicate-command` | acknowledged |

**No answer received?** Send the same command again with the same `commandId`, or the same create
with the same `clOrdId`. If it had been applied, the answer is the duplicate one, unless a create is refused
by another rule first ([above](#where-duplicates-are-checked-in-a-pipeline)); if not, it is judged now.
Sent again under a new id, a lifecycle command is judged by the order's state, a fill with a new `execId` is
booked twice, and an `OrderPlaceCmd` places a second market order if enough quantity is still unplaced.

The dispatcher logs a repeat as `<Type> repeated` at INFO, but a duplicate create as `refused`
([Logging and Tracing](../patterns/logging-and-tracing.md#one-line-per-command-spec-0141)).

## Same id, other content

An id that comes again with other content is a **conflict**: the command was never applied, and its sender must
not be told that it was (SPEC-0205). Nothing is written but the `REFUSED` row in the command log, whose reason
names the id and what differs, such as `lastQty 50 -> 60`.

| Repeated id | Compared |
|---|---|
| `execId` of a fill | `lastQty` and `lastPx` with the stored execution. A bust or correction leaves both as they were |
| `commandId`, both commands are fills | `orderId`, `execId`, `lastQty`, `lastPx` with the command stored in `order_events` |
| `commandId`, any other command | the type and every field (`CommandContent`), except those below |

- **Never compared:** `apiVersion`, `correlationId`, `causationId`, `sentAt`, `expectedOrderVersion`, the producer, and
  the venue's `text` and `transactTime`. They may differ when a sender resends.
- **Numbers are compared by value:** 100 equals 100.00.
- **A `commandId` that another order of the tree holds** is a conflict without a comparison. A command that was
  applied has its id on the order it names.
- **A fill that is stored** with the same `execId`, quantity and price is a repeat, even under the `commandId` of
  another command: nothing is missing.
- **A stored command that cannot be read** counts as the same, with a WARN line. A fill is then still checked
  against the stored executions, and is a conflict if it is not there.

| Command | REST | Kafka |
|---|---|---|
| Fact of the venue, such as a fill | 409 `urn:oms:error:conflicting-repeat` | dead-lettered at once; the order tree is held |
| Any other | 409 `urn:oms:error:conflicting-repeat` | refused and acknowledged |

A create is recognised by its `clOrdId` alone, whatever else it says. What an operator does:
[runbook](../../infrastructure/observability.md#a-refused-fact-of-the-venue).

## How senders make stable ids

A sender must derive its ids from what it reports, so that a resend carries the same ones.

| Sender | Ids |
|---|---|
| [Order entry](../../ui/order-entry.md) | one `clOrdId` per ticket |
| Exchange simulator, answers | `<orderId>-<kind>-<version>`, from the order message it answers |
| Exchange simulator, fills | `execId` from the order, its transact time and the fill's number (`ExecIds`); `commandId` = `FILL-<execId>` |
| Expiry and end of day | `<step>-<orderId>-<UTC day>` (`JobCommandIds`) |

## What a Kafka consumer must do

Every consumer of the event topics has to handle repeats itself. The relay can publish a message twice,
and a redriven message can arrive behind newer ones.

- **Orders** (`oms_orders`): ignore a message whose `version` is at or below the last one applied for that
  order.
- **Fills** (`oms_executions`, `oms_order_executions`): deduplicate on
  `(orderId, execId, orderVersion)`. The version belongs to the key, because a bust or correction is
  published for the same `execId`.
- **A consumer that writes to a database** stores that key in the same transaction as its effect.
- **A consumer that sends commands** derives the ids as in the table above.

The streaming service remembers the last version of the 100,000 orders used most recently
(`streaming.late-version-filter.max-orders`) and counts what it drops in
`streaming.order.events.dropped{reason="late-version"}`. That filter does not cover fills: a redelivered one can
reach a subscription without a filter, and the subscriber updates its row by key.

## Known gaps

- **Archiving frees the `clOrdId`.** An archived order leaves the primary with its keys, so its `clOrdId`
  can be used again. Its `orderId` cannot ([Retention and Archive](retention-and-archive.md#archiving-closed-orders)).

Tests: `DuplicateCommandIntegrationTest`, `ConflictingRepeatIntegrationTest`, `CommandContentTest`, `DeduplicateCommandTaskTest`, `DeduplicateExecutionTaskTest`, `LateVersionFilterTest`,
`OrderIdReuseIntegrationTest`, `ArchivedOrderIdIntegrationTest`.
Requirements: [FR-004](../../capabilities/functional-requirements/FR-004-reject-duplicate-client-order-id.md),
[FR-010](../../capabilities/functional-requirements/FR-010-deduplicate-lifecycle-commands.md),
[FR-104](../../capabilities/functional-requirements/FR-104-refuse-a-used-order-id.md).
