---
type: Use Case
title: "Audit and replay an order's history"
description: "Someone needs to know what happened to an order, who caused it, and what the order looked like at any point."
tags: [use-case, audit, history, who-did-what, replay]
status: stable
updated: "2026-12-28T23:22:01Z"
id: "UC-008"
actors: [/capabilities/actors/operations-user.md, /capabilities/actors/developer.md]
capability: "/capabilities/event-sourcing-and-replay.md"
---
# UC-008 Audit and replay an order's history

Someone needs to know what happened to an order, who caused it, and what the order looked like at any point.

Capability: [event-sourcing-and-replay](../event-sourcing-and-replay.md). Actors: [Operations User](../actors/operations-user.md), [Developer](../actors/developer.md).

## Preconditions

- The order has events.

## Main Flow

1. The user reads the order's command log: each logged command, its sender and its outcome. Some commands leave
   [no row](../../domain/model/command-log.md#what-is-not-logged).
2. The user reads the event log: each version with its command, its metadata and the changed fields.
3. A developer reconstructs the order at any version from its snapshot.

## Alternative Flows

- The state of an order does not match its events: the reconciliation job reports it and an alert fires.
- The events were written by an older version of the software: they are still readable.

## Postconditions

- The order's history is explained command by command.

## Requirements

- [FR-020 Record every order change as a versioned event](../functional-requirements/FR-020-append-event-per-change.md)
- [FR-021 Reconstruct orders from their events](../functional-requirements/FR-021-replay-orders.md)
- [FR-022 Leave no partial writes on failure](../functional-requirements/FR-022-atomic-command-processing.md)
- [FR-049 Log every command and its outcome](../functional-requirements/FR-049-log-every-command.md)
- [FR-051 Record who, where and what changed on every event](../functional-requirements/FR-051-record-event-metadata.md)
- [FR-052 Reconcile orders with their event log](../functional-requirements/FR-052-reconcile-event-log.md)
- [FR-078 Read the command log of an order](../functional-requirements/FR-078-read-the-command-log-of-an-order.md)
- [NFR-003 Complete audit trail of order changes](../non-functional-requirements/NFR-003-auditability.md)
- [NFR-008 Orders can be rebuilt from their events](../non-functional-requirements/NFR-008-replayability.md)
- [NFR-023 Old events stay readable](../non-functional-requirements/NFR-023-old-events-stay-readable.md)
