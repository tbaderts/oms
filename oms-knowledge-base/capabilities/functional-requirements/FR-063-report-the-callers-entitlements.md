---
type: Requirement
title: "Report the caller's entitlements"
description: "A signed-in user can ask which commands they may send and whether they are an operator, and the UI shows only the matching tabs."
tags: [functional, security, permissions, tabs]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-063"
priority: "should"
implementation: "implemented"
capability: "/capabilities/access-control.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/UserQueryController.java"
  - resource: "repo:oms-ui/frontend/src/services/entitlements.ts"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/api/UserQueryControllerWebMvcTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/security/EntitlementsMatchEnforcementWebTest.java"
  - resource: "repo:oms-ui/frontend/src/App.entitlements.test.tsx"
---
# Report the caller's entitlements

A signed-in user can ask which commands they may send and whether they are an operator, and the UI shows only the matching tabs.

- **Given** a signed-in user,
- **when** the UI calls `GET /api/query/me`,
- **then** the answer names their command types and whether they are `admin`, and the UI shows only the tabs that fit.

The answer uses the same rule as the check on the command itself, so a shown tab is not refused later.

Capability: [access-control](../access-control.md).
