---
type: Requirement
title: "Redrive a stuck outbox message"
description: "An operator can send a stuck outbox message again; it and the messages held behind it are published in order."
tags: [functional, operations, outbox, resend, retry]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-065"
priority: "must"
implementation: "implemented"
capability: "/capabilities/failure-recovery.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/OutboxRedriveService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/RedriveController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxRedriveIntegrationTest.java"
---
# Redrive a stuck outbox message

An operator can send a stuck outbox message again; it and the messages held behind it are published in order.

- **Given** an outbox message that was parked after its retries,
- **when** an operator redrives it,
- **then** the relay publishes it and then the messages held behind it, in order.

A message that is not parked answers `409`, an unknown one `404`, and neither changes anything. If the cause is still there, the relay parks the message again.

Capability: [failure-recovery](../failure-recovery.md).
