---
type: Requirement
title: "Keep refused venue facts for an operator"
description: "A fill or other venue answer that the order refuses is kept in the dead-letter topic instead of being dropped."
tags: [functional, operations, dead-letter, late-fill, venue]
status: stable
updated: "2027-01-02T08:08:37Z"
id: "FR-068"
priority: "must"
implementation: "implemented"
capability: "/capabilities/failure-recovery.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/VenueFactRefusedException.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/RefusalPolicy.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/VenueFactRefusalIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ConflictingRepeatIntegrationTest.java"
---
# Keep refused venue facts for an operator

A fill or other venue answer that the order refuses is kept in the dead-letter topic instead of being dropped.

- **Given** a fill, accept, reject, cancel or other answer of the venue that the order refuses,
- **when** it arrives over Kafka,
- **then** it is written to the dead-letter topic with the reason, and can be redriven once the cause is gone.

The trade or answer happened at the venue whether or not the OMS can apply it. A repeat of something already applied is acknowledged and not kept. One that reuses an id
with [other content](../../architecture/concepts/idempotence.md#same-id-other-content) is kept.

Capability: [failure-recovery](../failure-recovery.md).
