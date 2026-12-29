---
type: Requirement
title: "Send a snapshot, then live changes"
description: "A subscriber gets the current rows first, then a marker, then every later change, with no gap and no older version."
tags: [functional, streaming, snapshot, live-updates]
status: stable
updated: "2026-12-28T23:11:09Z"
id: "FR-080"
priority: "must"
implementation: "implemented"
capability: "/capabilities/real-time-streaming.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/client/OmsQueryClient.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/KafkaEventStreamProviderTest.java"
---
# Send a snapshot, then live changes

A subscriber gets the current rows first, then a marker, then every later change, with no gap and no older version.

- **Given** a subscriber that asks for a snapshot,
- **when** it subscribes to orders or executions,
- **then** it gets the current rows, the newest up to its limit, a `SNAPSHOT_END` marker with the matching count, then the changes since, and never a version older than the snapshot row.

Changes that arrive while the snapshot is read are held and sent after the marker.

Capability: [real-time-streaming](../real-time-streaming.md).
