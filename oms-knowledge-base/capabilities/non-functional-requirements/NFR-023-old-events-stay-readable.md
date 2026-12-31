---
type: Requirement
title: "Old events stay readable"
description: "Stored events of every older schema version can be read by the current code, and the stored rows are never rewritten."
tags: [non-functional, maintainability, schema-evolution, event-log]
status: stable
updated: "2026-12-31T08:37:48Z"
id: "NFR-023"
priority: "must"
implementation: "implemented"
capability: "/capabilities/event-sourcing-and-replay.md"
category: "maintainability"
metric: "Stored events that a reader cannot read after a schema change"
target: "0; an event of a newer version than the build knows is refused"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/eventlog/SnapshotUpcastChain.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/eventlog/OrderSnapshotCodec.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/OrderEventSchemaVersion.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/SnapshotUpcastIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/eventlog/SnapshotUpcastChainTest.java"
---
# NFR-023 Old events stay readable

Stored events of every older schema version can be read by the current code, and the stored rows are never rewritten.

| Category | Metric | Target |
|---|---|---|
| maintainability | Stored events that a reader cannot read after a schema change | 0; an event of a newer version than the build knows is refused |

## How it is met

Each event row has a `schema_version`; a row without one counts as version 1, and the current version is 1, so there are no steps yet.
`OrderSnapshotCodec` is the only way to read a snapshot. It runs an old one through the steps of `SnapshotUpcastChain` in
memory. A newer version ends in `UnsupportedEventSchemaVersionException` instead of a wrong order.

How to add a version: [Event Sourcing](../../architecture/concepts/event-sourcing.md).

## How it is verified

`SnapshotUpcastIntegrationTest`: event history and replay read an old row correctly, the stored rows
stay as they are, and every reader refuses a newer row. `SnapshotUpcastChainTest` covers the chain itself.

Capability: [Event Sourcing and Replay](../event-sourcing-and-replay.md).
