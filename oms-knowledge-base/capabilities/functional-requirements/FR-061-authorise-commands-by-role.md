---
type: Requirement
title: "Authorise commands by role"
description: "A command sent over REST by a caller without the role its type needs is forbidden and changes nothing."
tags: [functional, security, permissions, roles, forbidden]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-061"
priority: "must"
implementation: "implemented"
capability: "/capabilities/access-control.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/CommandAuthorizer.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/OmsRole.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/security/CommandAuthorizerTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandAuthorizationIntegrationTest.java"
---
# Authorise commands by role

A command sent over REST by a caller without the role its type needs is forbidden and changes nothing.

- **Given** a caller without a role the command type accepts,
- **when** they send the command over REST,
- **then** it is answered `403`, no order changes, and the command log has a `FORBIDDEN` row.

The four roles are `oms-client`, `oms-trader`, `oms-venue` and `oms-ops`; the role of each command is in [Command API](../../domain/interfaces/command-api.md#roles-per-command-type). Commands from Kafka and from the scheduler are not role-checked.

Capability: [access-control](../access-control.md).
