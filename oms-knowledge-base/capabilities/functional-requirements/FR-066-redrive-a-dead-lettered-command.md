---
type: Requirement
title: "Redrive a dead-lettered command"
description: "An operator can send a command from the dead-letter topic back to the command topic; it is applied once."
tags: [functional, operations, dead-letter, resend, retry]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-066"
priority: "must"
implementation: "implemented"
capability: "/capabilities/failure-recovery.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/CommandRedriveService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/RedriveController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandRedriveIntegrationTest.java"
---
# Redrive a dead-lettered command

An operator can send a command from the dead-letter topic back to the command topic; it is applied once.

- **Given** a record in `commands.oms-core.DLT`,
- **when** an operator redrives it,
- **then** it returns to the `commands` topic with its original key and content and is applied once, and the redrive is in the command log.

A second redrive of the same record is accepted, but the command it delivers is refused as a duplicate. The record stays in the dead-letter topic until Kafka removes it.

Capability: [failure-recovery](../failure-recovery.md).
